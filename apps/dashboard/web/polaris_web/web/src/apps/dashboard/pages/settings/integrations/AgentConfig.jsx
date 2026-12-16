import { Badge, Box, Button, Combobox, HorizontalGrid, HorizontalStack, LegacyCard, Listbox, Modal, Tag, Text, TextField, VerticalStack } from "@shopify/polaris";
import IntegrationsLayout from "./IntegrationsLayout";
import { useEffect, useState } from "react";
import Dropdown from "../../../components/layouts/Dropdown";
import api from "../../../pages/agent_team/api";
import func from "../../../../../util/func";
import { usePermissions } from "@/util/permissions";

const MODEL_TYPES = {
  ANTHROPIC: "ANTHROPIC",
  OPENAI: "OPENAI",
  AZURE_OPENAI: "AZURE_OPENAI",
  OLLAMA: "OLLAMA",
  DATABRICKS: "DATABRICKS",
  GITHUB_COPILOT: "GITHUB_COPILOT",
  GEMINI: "GEMINI",
  CLOUDFLARE: "CLOUDFLARE",
  VERTEX_AI: "VERTEX_AI",
  BEDROCK: "BEDROCK"
}

const OPENAI_MODELS = [
  { label: "GPT 4o", value: "gpt-4o-2024-08-06" },
  { label: "GPT 4o mini", value: "gpt-4o-mini-2024-07-18" },
  { label: "GPT 5", value: "gpt-5" },
  { label: "GPT 5 mini", value: "gpt-5-mini" },
  { label: "GPT 5 nano", value: "gpt-5-nano" },
  { label: "GPT 5.1", value: "gpt-5.1" },
  { label: "GPT 5.2", value: "gpt-5.2" },
  { label: "GPT 5.2 Pro", value: "gpt-5.2-pro" },
  { label: "GPT 5.4", value: "gpt-5.4" },
  { label: "GPT 5.4 mini", value: "gpt-5.4-mini" },
  { label: "GPT 5.4 nano", value: "gpt-5.4-nano" },
]

const ANTHROPIC_MODELS = [
  { label: "Claude Haiku 5.5", value: "claude-haiku-5-5" },
  { label: "Claude Sonnet 5.5", value: "claude-sonnet-5-5" },
  { label: "Claude Sonnet 4.6", value: "claude-sonnet-4-6" },
  { label: "Claude Haiku 4.5", value: "claude-haiku-4-5" },
  { label: "Claude Opus 4.8", value: "claude-opus-4-8" },
  { label: "Claude Opus 4.7", value: "claude-opus-4-7" },
  { label: "Claude Opus 4.6", value: "claude-opus-4-6" }
]


const OLLAMA_MODELS = [
  { label: "Qwen small-qwen2.5:0.5b", value: "qwen2.5:0.5b" },
  { label: "Qwen latest-qwen3:8b", value: "qwen3:8b" },
  { label: "Qwen 3 latest-qwen3:latest", value: "qwen3:latest" }
]

const DATABRICKS_MODELS = [
  { label: "Databricks GPT 5.4", value: "databricks-gpt-5-4" },
  { label: "Databricks GPT 5", value: "databricks-gpt-5" },
  { label: "Databricks GPT 5 Nano", value: "databricks-gpt-5-nano" },
  { label: "Databricks Claude Opus 4.6", value: "databricks-claude-opus-4-6" },
  { label: "Databricks Claude Sonnet 4.6", value: "databricks-claude-sonnet-4-6" },
  { label: "Databricks Gemini 2.5 Pro", value: "databricks-gemini-2-5-pro" },
  { label: "Databricks Gemini 2.5 Flash", value: "databricks-gemini-2-5-flash" },
  { label: "Databricks BGE Large EN", value: "databricks-bge-large-en" },
  { label: "Databricks Meta Llama 3.1 8B Instruct", value: "databricks-meta-llama-3-1-8b-instruct" },
  { label: "Databricks Gemma 3 12B", value: "databricks-gemma-3-12b" },
  { label: "Databricks Qwen3 Next 80B A3B Instruct", value: "databricks-qwen3-next-80b-a3b-instruct" },
]

// GitHub Copilot Models - Famous models available through Copilot
const GITHUB_COPILOT_MODELS = [
  { label: "Claude Sonnet 4.5", value: "claude-sonnet-4.5" },
  { label: "Claude Sonnet 4.6", value: "claude-sonnet-4.6" },
  { label: "Claude Haiku 4.5", value: "claude-haiku-4.5" },
  { label: "GPT-4.1", value: "gpt-4.1" },
  { label: "GPT-4o", value: "gpt-4o" },
  { label: "GPT-4o mini", value: "gpt-4o-mini" },
  { label: "GPT-5 mini", value: "gpt-5-mini" },
  { label: "GPT-5.2", value: "gpt-5-2" },
  { label: "GPT-5.4", value: "gpt-5-4" },
  { label: "Gemini 2.5 Pro", value: "gemini-2-5-pro" },
  { label: "Gemini 3.1 Pro (Preview)", value: "gemini-3-1-pro-preview" },
  { label: "Gemini 3 Flash (Preview)", value: "gemini-3-flash-preview" },
  { label: "Grok Code Fast 1", value: "grok-code-fast-1" },
  { label: "Raptor mini (Preview)", value: "raptor-mini-preview" },
]

const GEMINI_MODELS = [
  { label: "Gemini 2.5 Flash", value: "gemini-2.5-flash" },
  { label: "Gemini 2.5 Flash-Lite", value: "gemini-2.5-flash-lite" },
  { label: "Gemini 3.5 Flash", value: "gemini-3.5-flash" },
  { label: "Gemini 3.1 Flash-Lite", value: "gemini-3.1-flash-lite" },
  { label: "Gemini 2.5 Pro", value: "gemini-2-5-pro" },
  { label: "Gemini 3.1 Pro (Preview)", value: "gemini-3-1-pro-preview" },
  { label: "Gemini 3 Flash (Preview)", value: "gemini-3-flash-preview" },
]

// Known model ids offered as suggestions; any other id can still be typed.
const MODEL_SUGGESTIONS = {
  [MODEL_TYPES.OPENAI]: OPENAI_MODELS,
  [MODEL_TYPES.AZURE_OPENAI]: OPENAI_MODELS,
  [MODEL_TYPES.ANTHROPIC]: ANTHROPIC_MODELS,
  [MODEL_TYPES.OLLAMA]: OLLAMA_MODELS,
  [MODEL_TYPES.DATABRICKS]: DATABRICKS_MODELS,
  [MODEL_TYPES.GITHUB_COPILOT]: GITHUB_COPILOT_MODELS,
  [MODEL_TYPES.GEMINI]: GEMINI_MODELS,
}

const MODEL_PLACEHOLDERS = {
  [MODEL_TYPES.ANTHROPIC]: "e.g. claude-sonnet-4-6",
  [MODEL_TYPES.OPENAI]: "e.g. gpt-5-mini",
  [MODEL_TYPES.AZURE_OPENAI]: "Deployment name, e.g. gpt-4o or google--gemma-4-e2b-it",
  [MODEL_TYPES.OLLAMA]: "e.g. qwen3:8b",
  [MODEL_TYPES.DATABRICKS]: "e.g. databricks-claude-sonnet-4-6",
  [MODEL_TYPES.GITHUB_COPILOT]: "e.g. claude-sonnet-4.6",
  [MODEL_TYPES.GEMINI]: "e.g. gemini-2.5-flash",
  [MODEL_TYPES.CLOUDFLARE]: "e.g. @cf/meta/llama-3.3-70b-instruct-fp8-fast",
  [MODEL_TYPES.VERTEX_AI]: "e.g. gemma-3-27b-it",
  [MODEL_TYPES.BEDROCK]: "e.g. us.anthropic.claude-haiku-4-5-20251001-v1:0",
}

const MODEL_TYPE_LABELS = {
  [MODEL_TYPES.OPENAI]: "OpenAI",
  [MODEL_TYPES.ANTHROPIC]: "Anthropic",
  [MODEL_TYPES.AZURE_OPENAI]: "Azure OpenAI",
  [MODEL_TYPES.OLLAMA]: "OLLAMA",
  [MODEL_TYPES.DATABRICKS]: "Databricks",
  [MODEL_TYPES.GITHUB_COPILOT]: "GitHub Copilot",
  [MODEL_TYPES.GEMINI]: "Gemini",
  [MODEL_TYPES.CLOUDFLARE]: "Cloudflare",
  [MODEL_TYPES.VERTEX_AI]: "Vertex AI",
  [MODEL_TYPES.BEDROCK]: "AWS Bedrock",
}

const ALL_PROVIDERS = Object.values(MODEL_TYPES)
// Providers Akto's LLM features can call, so the only ones offered for a feature's own model.
const FEATURE_PROVIDERS = [MODEL_TYPES.OPENAI, MODEL_TYPES.ANTHROPIC, MODEL_TYPES.AZURE_OPENAI]

/*
 * Default model categories. Each one uses Akto's default model until the user sets their own,
 * which is saved as an agent model named `reservedName`.
 */
const AGENT_CATEGORIES = [
  {
    key: "ask-akto",
    title: "Ask Akto",
    description: "Answers and suggestions in Ask Akto.",
    reservedName: "ask-akto",
    providers: ALL_PROVIDERS,
    features: [
      { title: "Ask Akto" },
      { title: "Suggested questions", reservedName: "ask-akto-suggestions" },
    ],
  },
  {
    key: "insights-analysis",
    title: "Insights & analysis",
    description: "AI that summarises activity, explains findings and checks test results.",
    reservedName: "insights-analysis",
    providers: ALL_PROVIDERS,
    features: [
      { title: "Insights and posture narratives", reservedName: "insights-narratives" },
      { title: "Profile and activity summaries", reservedName: "activity-summaries" },
      { title: "Test editor AI", reservedName: "test-editor" },
      { title: "Analyze vulnerability", reservedName: "vulnerability-analysis" },
    ],
  },
  {
    key: "red-teaming",
    title: "Red teaming",
    description: "Attacks AI agents and LLM apps to find unsafe behaviour.",
    reservedName: "red-teaming",
    providers: ALL_PROVIDERS,
    // Red teaming has a default model for these providers, and a fast model for its quick steps.
    modelOptionalFor: [MODEL_TYPES.ANTHROPIC, MODEL_TYPES.BEDROCK, MODEL_TYPES.VERTEX_AI],
    fastModel: true,
    features: [
      { title: "Red teaming" },
      { title: "Prompt hardening", reservedName: "prompt-hardening" },
    ],
  },
  {
    key: "guardrails",
    title: "Guardrails",
    description: "Checks prompts, responses and tools against your policies.",
    reservedName: "guardrails",
    providers: ALL_PROVIDERS,
    features: [
      { title: "Guardrail suggestions and compliance", reservedName: "guardrail-suggestions" },
      { title: "Agent Guard labelling", reservedName: "agent-guard-labelling" },
      { title: "MCP tool maliciousness", reservedName: "mcp-tool-maliciousness" },
      { title: "Conversation continuity", reservedName: "conversation-continuity" },
      {
        title: "Guardrails Validation",
        reservedName: "guardrails-validation",
        // Agent Guard runs the final verdict on Anthropic only.
        providers: [MODEL_TYPES.ANTHROPIC],
      },
    ],
  },
  {
    key: "smart-testing",
    title: "Smart testing",
    description: "AI pentesting that plans and runs tests against your APIs.",
    reservedName: "smart-testing",
    providers: ALL_PROVIDERS,
    features: [{ title: "API Pentesting" }],
  },
]

const RESERVED_NAMES_HELP = "Each category uses Akto's default model until you set your own."

function getApiKeyField(type) {
  let title = "API Key"
  let placeholder = "API Key for the model"
  let multiline = false
  if (type === MODEL_TYPES.OLLAMA) {
    title = "API Key (Optional)"
    placeholder = "API Key for the model (optional)"
  } else if (type === MODEL_TYPES.CLOUDFLARE) {
    placeholder = "Cloudflare API token"
  } else if (type === MODEL_TYPES.VERTEX_AI) {
    title = "Service account JSON"
    placeholder = "Contents of the Google service-account key file"
    multiline = true
  } else if (type === MODEL_TYPES.BEDROCK) {
    title = "Bedrock API Key (Optional)"
    placeholder = "Leave empty to use the service's own AWS credentials (e.g. an IAM role)"
  }
  return { title, id: "apiKey", placeholder, multiline }
}

/*
 * Free-text model field with the provider's known models as suggestions: typing filters
 * the list, picking an entry fills it in, and any other typed id is kept as-is.
 */
function ModelComboField({ label, placeholder, helpText, value, suggestions, onChange }) {
  const text = value || ""
  const query = text.trim().toLowerCase()
  // Show everything when empty or when the value is exactly a listed id (just picked).
  const showAll = !query || suggestions.some((s) => s.value.toLowerCase() === query)
  const options = showAll
    ? suggestions
    : suggestions.filter((s) => s.value.toLowerCase().includes(query) || s.label.toLowerCase().includes(query))

  return (
    <Combobox
      activator={
        <Combobox.TextField
          label={label}
          placeholder={placeholder}
          helpText={helpText}
          value={text}
          onChange={onChange}
          autoComplete="off"
        />
      }
    >
      {options.length > 0 ? (
        <Listbox onSelect={onChange}>
          {options.map((option) => (
            <Listbox.Option key={option.value} value={option.value} selected={option.value === text}>
              {`${option.label} (${option.value})`}
            </Listbox.Option>
          ))}
        </Listbox>
      ) : null}
    </Combobox>
  )
}

function isModelOptional(category, type) {
  return (category.modelOptionalFor || []).includes(type)
}

function getModelSections(type, data, setData, category) {
  let sections = []

  sections.push(getApiKeyField(type))

  const modelOptional = isModelOptional(category, type)
  sections.push({
    title: modelOptional ? "Model (Optional)" : "Model",
    id: "model",
    suggestions: MODEL_SUGGESTIONS[type] || [],
    placeholder: MODEL_PLACEHOLDERS[type],
    helpText: modelOptional ? `If empty, ${category.title.toLowerCase()} uses its default ${MODEL_TYPE_LABELS[type]} model.` : undefined,
  })

  if (category.fastModel) {
    sections.push({
      title: "Fast model (Optional)",
      id: "fastModel",
      suggestions: MODEL_SUGGESTIONS[type] || [],
      placeholder: "Cheaper/faster model id for quick sub-tasks",
      helpText: "Used for quick steps; defaults to the model above.",
    })
  }

  switch (type) {
    case MODEL_TYPES.CLOUDFLARE:
      sections.push({
        title: "Cloudflare Account ID",
        id: "cloudflareAccountId",
        placeholder: "Your Cloudflare account ID",
      })
      break;
    case MODEL_TYPES.DATABRICKS:
      sections.push({
        title: "Databricks Model Serving Endpoint or AI Gateway Endpoint",
        id: "databricksEndpoint",
        placeholder: "The URL for your Databricks model serving or AI Gateway endpoint",
      })
      break;
    case MODEL_TYPES.OPENAI:
      sections.push({
        title: "Chat completions URL (Optional)",
        id: "chatCompletionsUrl",
        placeholder: "https://us.api.openai.com/v1/chat/completions",
        helpText: "If empty, https://us.api.openai.com/v1/chat/completions is used.",
      })
      break;
    case MODEL_TYPES.AZURE_OPENAI:
      sections.push({
        title: "Azure OpenAI Endpoint",
        id: "azureOpenAIEndpoint",
        placeholder: "The base URL for your Azure OpenAI resource",
      })
      break;
    case MODEL_TYPES.OLLAMA:
      sections.push({
        title: "OLLAMA Server Endpoint",
        id: "ollamaAIEndpoint",
        placeholder: "The base URL for your OLLAMA server",
      })
      break;
    case MODEL_TYPES.VERTEX_AI:
      sections.push(
        { title: "GCP Project ID", id: "vertexProjectId", placeholder: "e.g. my-gcp-project" },
        { title: "Location", id: "vertexLocation", placeholder: "e.g. us-central1" },
        { title: "Endpoint ID", id: "vertexEndpointId", placeholder: "Vertex AI endpoint ID serving the model" },
        {
          title: "Dedicated endpoint domain (Optional)",
          id: "vertexEndpointDomain",
          placeholder: "e.g. 1234567890.us-central1-1234.prediction.vertexai.goog",
        },
      )
      break;
    case MODEL_TYPES.BEDROCK:
      sections.push({ title: "AWS Region", id: "awsRegion", placeholder: "e.g. us-east-1" })
      break;
    default:
      break;
  }

  for (let section of sections) {
    const setValue = (value) => setData({ ...data, [section.id]: value })
    section.component = section.suggestions ? (
      <ModelComboField
        key={`${section.id}-${type}`}
        label={section.title}
        placeholder={section.placeholder}
        helpText={section.helpText}
        value={data[section.id]}
        suggestions={section.suggestions}
        onChange={setValue}
      />
    ) : (
      <TextField
        key={section.id}
        label={section.title}
        placeholder={section.placeholder}
        multiline={section.multiline ? 4 : undefined}
        helpText={section.helpText}
        value={data[section.id]}
        onChange={setValue}
      />
    )
  }

  return sections

}

// Features with a reservedName (LlmServices FEATURE_*) can have their own model, used ahead of the category's.
function featureTargetsOf(category) {
  return category.features
    .filter((f) => f.reservedName)
    .map((f) => ({ providers: FEATURE_PROVIDERS, ...f, key: f.reservedName }))
}

// The category itself, then its features: the targets a model can be saved for.
function targetsOf(category) {
  return [category, ...featureTargetsOf(category)]
}

function AgentConfig() {

  const { canCall } = usePermissions()
  let cardContent = "Configure agents to unlock the magical power of LLMs and make your security team more efficient. Akto's agents can be used to look for false positives, analyze traffic and much more."

  const [modalCategory, setModalCategory] = useState(null)
  const [modalTarget, setModalTarget] = useState(null)
  const [data, setData] = useState({})
  const [modelType, setModelType] = useState(MODEL_TYPES.OPENAI)
  const [modelList, setModelList] = useState([])
  const [saving, setSaving] = useState(false)

  async function fetchModels() {
    await api.getAgentModels().then((res) => {
      if (res && res.models) {
        setModelList(res.models);
      }
    })
  }

  useEffect(() => {
    fetchModels()
  }, [])

  function findCategoryModel(category) {
    return modelList.find((m) => m.name === category.reservedName)
  }

  function typeOf(model) {
    return model?.type?._name || model?.type
  }

  function summaryOf(target) {
    const custom = findCategoryModel(target)
    const typeName = typeOf(custom)
    const providerLabel = custom ? (MODEL_TYPE_LABELS[typeName] || typeName) : null
    const modelText = custom ? (custom.params?.model || `Default ${providerLabel} model`) : "Akto managed"
    return { custom, providerLabel, modelText }
  }

  function openModal(category, target = category) {
    setModalCategory(category)
    selectTarget(target)
  }

  function selectTarget(target) {
    const currentType = typeOf(findCategoryModel(target))
    // Start from the current provider when it is allowed here, else the target's first one.
    setModelType(target.providers.includes(currentType) ? currentType : target.providers[0])
    setData({})
    setModalTarget(target)
  }

  function closeModal() {
    setData({})
    setModalTarget(null)
    setModalCategory(null)
  }

  const modelMissing = modalTarget && !isModelOptional(modalTarget, modelType) && !(data.model || "").trim()

  async function saveModel() {
    const target = modalTarget
    setSaving(true)
    try {
      // Names are unique, so an existing custom model for this target is replaced.
      if (findCategoryModel(target)) {
        await api.deleteAgentModel({ name: target.reservedName })
      }
      await api.saveAgentModel({ type: modelType, ...data, name: target.reservedName })
      func.setToast(true, false, `Model set for ${target.title}`)
      closeModal()
    } finally {
      setSaving(false)
      await fetchModels()
    }
  }

  async function useAktoDefault(target) {
    await api.deleteAgentModel({ name: target.reservedName })
    func.setToast(true, false, `${target.title} now uses Akto's default model`)
    await fetchModels()
  }

  function resetButton(target, providerLabel) {
    return (
      <Button
        plain
        monochrome
        removeUnderline
        onClick={() => func.showConfirmationModal(
          `${target.title} will stop using your ${providerLabel} model and go back to Akto's default model.`,
          "Reset",
          () => useAktoDefault(target)
        )}
        disabled={!canCall('api/deleteAgentModel')}
      >
        Reset to default
      </Button>
    )
  }

  function renderFeatureModel(category, feature) {
    const { custom, providerLabel, modelText } = summaryOf(feature)
    if (!custom) return null
    return (
      <VerticalStack gap="1" key={feature.key}>
        <Text color="subdued" variant="bodySm" fontWeight="medium">{feature.title}</Text>
        <Text variant="headingSm" as="p" breakWord>{modelText}</Text>
        <Text color="subdued" variant="bodySm">{providerLabel}</Text>
        <HorizontalStack gap="3">
          <Button
            plain
            removeUnderline
            onClick={() => openModal(category, feature)}
            disabled={!canCall('api/saveAgentModel') || !canCall('api/deleteAgentModel')}
          >
            Change model
          </Button>
          {resetButton(feature, providerLabel)}
        </HorizontalStack>
      </VerticalStack>
    )
  }

  function renderCategory(category) {
    const { custom, providerLabel, modelText } = summaryOf(category)
    const anyCustom = targetsOf(category).some((t) => findCategoryModel(t))
    return (
      <LegacyCard key={category.key}>
        <HorizontalGrid columns={{ xs: "1fr", md: "1fr 300px" }}>
          <Box padding="5">
            <VerticalStack gap="3">
              <HorizontalStack gap="2" blockAlign="center">
                <Text variant="headingMd" as="h3">{category.title}</Text>
                {anyCustom ? <Badge status="success">Custom</Badge> : <Badge>Akto default</Badge>}
              </HorizontalStack>
              <Text color="subdued">{category.description}</Text>
              <HorizontalStack gap="2">
                {category.features.map((f) => <Tag key={f.title}>{f.title}</Tag>)}
              </HorizontalStack>
            </VerticalStack>
          </Box>
          <Box padding="5" background="bg-subdued" borderInlineStartWidth="1" borderColor="border-subdued">
            <VerticalStack gap="4">
              <VerticalStack gap="1">
                <Text color="subdued" variant="bodySm" fontWeight="medium">MODEL IN USE</Text>
                <Text variant="headingSm" as="p" breakWord>{modelText}</Text>
                <Text color="subdued" variant="bodySm">{custom ? providerLabel : "No setup needed"}</Text>
              </VerticalStack>
              {featureTargetsOf(category).map((feature) => renderFeatureModel(category, feature))}
              <VerticalStack gap="2" inlineAlign="start">
                <Button
                  primary
                  onClick={() => openModal(category)}
                  disabled={!canCall('api/saveAgentModel') || (custom && !canCall('api/deleteAgentModel'))}
                >
                  {custom ? "Change model" : "Use own model"}
                </Button>
                {custom ? resetButton(category, providerLabel) : null}
              </VerticalStack>
            </VerticalStack>
          </Box>
        </HorizontalGrid>
      </LegacyCard>
    )
  }

  const Card = (
    <VerticalStack gap="3">
      <VerticalStack gap="1">
        <Text variant="headingMd" as="h2">Models by feature</Text>
        <Text color="subdued">{RESERVED_NAMES_HELP}</Text>
      </VerticalStack>
      <VerticalStack gap="3">
        {AGENT_CATEGORIES.map(renderCategory)}
      </VerticalStack>
      {modalCategory ? (
        <Modal
          open
          onClose={closeModal}
          title={`Use own model for ${modalCategory.title}`}
          primaryAction={{
            content: 'Save',
            onAction: saveModel,
            loading: saving,
            disabled: modelMissing || !canCall('api/saveAgentModel'),
          }}
          secondaryActions={[{ content: 'Cancel', onAction: closeModal }]}
        >
          <Modal.Section>
            <VerticalStack gap="4">
              {featureTargetsOf(modalCategory).length > 0 ? (
                <Dropdown
                  id={`model-target-${modalCategory.key}`}
                  key={`model-target-${modalCategory.key}`}
                  label="Use for"
                  menuItems={targetsOf(modalCategory).map((t) => ({
                    label: t === modalCategory ? `${t.title} (All features)` : t.title,
                    value: t.key,
                  }))}
                  initial={modalTarget.key}
                  selected={(key) => {
                    const target = targetsOf(modalCategory).find((t) => t.key === key)
                    if (target) selectTarget(target)
                  }} />
              ) : null}
              <Dropdown
                id={`model-type-${modalTarget.key}`}
                key={`model-type-${modalTarget.key}`}
                label="Provider"
                menuItems={modalTarget.providers.map((t) => ({ label: MODEL_TYPE_LABELS[t], value: t }))}
                initial={modelType}
                selected={(value) => {
                  setModelType(value)
                  setData({})
                }} />
            </VerticalStack>
          </Modal.Section>
          <Modal.Section>
            <VerticalStack gap="2">
              {getModelSections(modelType, data, setData, modalTarget).map((section) => section.component)}
            </VerticalStack>
          </Modal.Section>
        </Modal>
      ) : null}
    </VerticalStack>
  )

  return (
    <IntegrationsLayout title="Agents configuration"
      cardContent={cardContent}
      component={Card}
      readOnly={!canCall('api/saveAgentModel')}
    />
  )
}

export default AgentConfig;
