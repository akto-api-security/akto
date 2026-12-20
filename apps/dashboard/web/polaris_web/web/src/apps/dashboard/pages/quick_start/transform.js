import {Avatar, Badge} from "@shopify/polaris"
import { lazy, Suspense } from "react"
import PostmanSource from "./components/PostmanSource"
import BurpSource from "./components/BurpSource"
import HybridSaasSource from "./components/HybridSaasSource"
import RuntimeTokenField from "./components/RuntimeTokenField"
import DifyConnector from "./components/DifyConnector"
import AgenticShield from "./components/AgenticShield"
import AwsSource from "./components/AwsSource"
import FargateSource from "./components/FargateSource"
import Kubernetes from "./components/Kubernetes"
import BannerComponent from "./components/shared/BannerComponent"
import OpenApiSource from "./components/OpenApiSource"
import ApiInventoryFromSourceCode from "./components/ApiInventoryFromSourceCode"
import func from "@/util/func"
import AddOnComponenet from "./components/shared/AddOnComponenet"
import BitBucketSource from "./components/BitBucketSource"
import GithubSource from "./components/GithubSource"
import AktoJax from "./components/AktoJax"  
import McpScan from "./components/McpScan" 
import AiAgentScan from "./components/AiAgentScan"
import AIAgentConnectorImport from "./components/AIAgentConnectorImport"
import { isGenAISecurityCategory, isMCPSecurityCategory, isAgenticSecurityCategory, isDastCategory, isApiSecurityCategory, isEndpointSecurityCategory } from "../../../main/labelHelper"
import McpRecon from "./components/McpRecon"
import McpProxy from "./components/McpProxy"
import AwsLogAccountComponent from "./components/shared/AwsLogAccountComponent"
import McpGateway from "./McpGateway"
import AIAgentsGateway from "./AIAgentsGateway"
import ImpervaImport from "./components/ImpervaImport"
import BrowserExtension from "./components/BrowserExtension"
import CursorHook from "./components/CursorHook"
import {
    CONNECTOR_TYPE_N8N,
    CONNECTOR_NAME_N8N,
    DESCRIPTION_N8N,
    DOCS_URL_N8N,
    INTERVAL_N8N,
    N8N_FIELDS,
    CONNECTOR_TYPE_LANGCHAIN,
    CONNECTOR_NAME_LANGCHAIN,
    DESCRIPTION_LANGCHAIN,
    DOCS_URL_LANGCHAIN,
    INTERVAL_LANGCHAIN,
    LANGCHAIN_FIELDS,
    CONNECTOR_TYPE_COPILOT_STUDIO,
    CONNECTOR_NAME_COPILOT_STUDIO,
    DESCRIPTION_COPILOT_STUDIO,
    DOCS_URL_COPILOT_STUDIO,
    INTERVAL_COPILOT_STUDIO,
    COPILOT_STUDIO_FIELDS,
    CONNECTOR_TYPE_AZURE_FOUNDRY,
    CONNECTOR_NAME_AZURE_FOUNDRY,
    DESCRIPTION_AZURE_FOUNDRY,
    DOCS_URL_AZURE_FOUNDRY,
    INTERVAL_AZURE_FOUNDRY,
    FOUNDRY_FIELDS,
    CONNECTOR_TYPE_GCP_VERTEX_AI,
    CONNECTOR_NAME_GCP_VERTEX_AI,
    DESCRIPTION_GCP_VERTEX_AI,
    DOCS_URL_GCP_VERTEX_AI,
    INTERVAL_GCP_VERTEX_AI,
    GCP_VERTEX_AI_FIELDS,
    CONNECTOR_TYPE_DATABRICKS,
    CONNECTOR_NAME_DATABRICKS,
    DESCRIPTION_DATABRICKS,
    DOCS_URL_DATABRICKS,
    INTERVAL_DATABRICKS,
    DATABRICKS_FIELDS,
    CONNECTOR_TYPE_SNOWFLAKE,
    CONNECTOR_NAME_SNOWFLAKE,
    DESCRIPTION_SNOWFLAKE,
    DOCS_URL_SNOWFLAKE,
    INTERVAL_SNOWFLAKE,
    SNOWFLAKE_FIELDS,
    CONNECTOR_TYPE_VERTEX_AI_CUSTOM_DEPLOYED_MODEL,
    CONNECTOR_NAME_VERTEX_AI_CUSTOM_DEPLOYED_MODEL,
    DESCRIPTION_VERTEX_AI_CUSTOM_DEPLOYED_MODEL,
    DOCS_URL_VERTEX_AI_CUSTOM_DEPLOYED_MODEL,
    INTERVAL_VERTEX_AI_CUSTOM_DEPLOYED_MODEL,
    VERTEX_AI_CUSTOM_DEPLOYED_MODEL_FIELDS,
    CONNECTOR_TYPE_SALESFORCE,
    CONNECTOR_NAME_SALESFORCE,
    DESCRIPTION_SALESFORCE,
    DOCS_URL_SALESFORCE,
    INTERVAL_SALESFORCE,
    SALESFORCE_FIELDS,
    CONNECTOR_TYPE_ANTHROPIC,
    CONNECTOR_NAME_ANTHROPIC,
    DESCRIPTION_ANTHROPIC,
    DOCS_URL_ANTHROPIC,
    INTERVAL_ANTHROPIC,
    ANTHROPIC_FIELDS,
    CONNECTOR_TYPE_OPENAI,
    CONNECTOR_NAME_OPENAI,
    DESCRIPTION_OPENAI,
    DOCS_URL_OPENAI,
    INTERVAL_OPENAI,
    OPENAI_FIELDS
} from "./constants/aiAgentConnectorConstants"
import MicrosoftDefenderConnector from "./components/MicrosoftDefenderConnector"
import MicrosoftDefenderRunQueriesConnector from "./components/MicrosoftDefenderRunQueriesConnector"
import SentinelOneConnector from "./components/SentinelOneConnector"
import WizSource from "./components/WizSource"
import CrowdStrikeConnector from "./components/CrowdStrikeConnector"
import AtlasS3ExportConnector from "./components/AtlasS3ExportConnector"
import CopilotStudioMultiEnvImport from "./components/CopilotStudioMultiEnvImport"
import {
    CONNECTOR_NAME_COPILOT_STUDIO_MULTI_ENV,
    DESCRIPTION_COPILOT_STUDIO_MULTI_ENV,
    DOCS_URL_COPILOT_STUDIO_MULTI_ENV
} from "./constants/aiAgentConnectorConstants"

const mirroringObj = {
    icon: '/public/aws.svg',
    label: "AWS Mirroring",
    text: "You can deploy Akto in AWS and collect traffic through traffic mirroring.",
    docsUrl: 'https://docs.akto.io/traffic-connector/mirroring/amazon-aws',
    key: "AWS",
    component: <AwsSource />
}
const apigeeObj = {
    icon: '/public/apigee.svg',
    label: "Apigee",
    text: "Apigee setup is recommended if you are using Google's Apigee API Management platform to design, secure, and scale your APIs.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/gcp-services/connect-akto-with-apigee',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-apigee'
    },
    key: "Apigee",
    component: <AddOnComponenet/>
}

const iisObj = {
    icon: '/public/iis.svg',
    label: "IIS",
    text: "IIS setup is recommended if you are using Microsoft's Internet Information Services to host your applications.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-iis',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-iis'
    },
    key: "IIS",
    component: <AddOnComponenet/>
}

const githubObj = {
    icon: '/public/github.svg',
    label: "GitHub",
    text: "We recommend setting up GitHub if you want to connect and retrieve APIs directly from your source code hosted on GitHub.",
    docsUrl: 'https://docs.akto.io/traffic-connector',
    key: "GitHub",
    component: <GithubSource/>
}

const gitlabObj = {
    icon: '/public/gitlab.svg',
    label: "GitLab",
    text: "We recommend setting up GitLab if you want to connect and retrieve APIs directly from your source code hosted on GitLab.",
    docsUrl: 'https://docs.akto.io/traffic-connector/source-code/gitlab',
    key: "GitLab",
    component: <AddOnComponenet/>
}

const bitbucketObj = {
    icon: '/public/bitbucket.svg',
    label: "Bitbucket",
    text: "We recommend setting up Bitbucket if you want to connect and retrieve APIs directly from your source code hosted on Bitbucket.",
    docsUrl: 'https://docs.akto.io/traffic-connector',
    key: "Bitbucket",
    component: <BitBucketSource/>
}

const azureObj = {
    icon: '/public/azure.svg',
    label: "Azure API Gateway",
    text: "Azure API Gateway setup is recommended if you are using Azure's API Management service to manage, secure, and analyze your APIs.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-azure-api-management',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-azure-api-management'
    },
    key: "Azure",
    component: <AddOnComponenet/>
}

const cloudflareObj = {
    icon: '/public/cloudflare.svg',
    label: "Cloudflare",
    text: "You should use Cloudflare as a traffic connector if you are leveraging Cloudflare's CDN and security features to manage and optimize your API traffic.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-cloudflare',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-cloudflare'
    },
    key: "Cloudflare",
    component: <AddOnComponenet/>
}

const f5Obj = {
    icon: '/public/f5.svg',
    label: "F5",
    text: "F5 setup is recommended if you are using F5's BIG-IP as an API gateway or load balancer to manage and control your API traffic.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-f5',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-f5'
    },
    key: "F5",
    component: <AddOnComponenet/>
}

const goObj = {
    icon: '/public/go.svg',
    label: "Go",
    text: "Use where Go-based services are deployed.",
    docsUrl: 'https://docs.akto.io/traffic-connector',
    key: "Go",
    component: <AddOnComponenet/>
}

const haproxyObj = {
    icon: '/public/haproxy.svg',
    label: "HA Proxy",
    text: "HA Proxy should be used as a traffic connector if you are leveraging HA Proxy for load balancing, high availability, and proxying HTTP and TCP-based applications.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-haproxy',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-haproxy'
    },
    key: "HAproxy",
    component: <AddOnComponenet/>
}

const javaObj = {
    icon: '/public/java.svg',
    label: "Java",
    text: "You can use Akto's Java agent to capture API traffic directly from your Java applications.",
    docsUrl: 'https://docs.akto.io/traffic-connector',
    key: "Java",
    component: <AddOnComponenet/>
}

const kongmeshObj = {
    icon: '/public/kongmesh.svg',
    label: "Kong Mesh",
    text: "Use this set-up if you are utilizing Kong's service mesh capabilities to manage and secure your microservices and APIs.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-kong-mesh',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-kong-mesh'
    },
    key: "Kong Mesh",
    component: <AddOnComponenet/>
}

const layer7Obj = {
    icon: '/public/layer7.svg',
    label: "Layer 7",
    text: "Layer7 is recommended if you are using CA Technologies' Layer7 API Management for securing and managing your APIs.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-layer7-api-gateway',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-layer7-api-gateway'
    },
    key: "Layer 7",
    component: <AddOnComponenet/>
}

const nodejsObj = {
    icon: '/public/nodejs.svg',
    label: "NodeJS",
    text: "This setup is ideal for environments where NodeJS-based services are deployed, ensuring seamless integration and real-time traffic monitoring.",
    docsUrl: 'https://docs.akto.io/traffic-connector',
    key: "NodeJS",
    component: <AddOnComponenet/>
}

const openshiftObj = {
    icon: '/public/openshift.svg',
    label: "OpenShift",
    text: "OpenShift should be used as a traffic connector if you are deploying and managing containerized applications using OpenShift.",
    docsUrl: 'https://docs.akto.io/getting-started/quick-start-with-akto-self-hosted/openshift-deploy',
    key: "OpenShift",
    component: <AddOnComponenet/>
}

const threescaleObj = {
    icon: '/public/threescale.svg',
    label: "3Scale",
    text: "This setup is recommended if your APIs are managed by 3scale.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-3scale',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-3scale'
    },
    key: "3Scale",
    component: <AddOnComponenet/>
}

const beanStalkObj = {
    icon: '/public/beanstalk.svg',
    label: "AWS Beanstalk",
    text: "You can deploy Akto in AWS and collect traffic through mirroring on your AWS Beanstalk setup.",
    docsUrl: 'https://docs.akto.io/traffic-connector/aws-services/aws-beanstalk',
    component: <AddOnComponenet/>,
    key: "Bean Stalk",
}

const eksObj = {
    icon: '/public/eks.svg',
    label: 'AWS EKS',
    text: "You can deploy Akto in AWS and collect traffic through a daemonset on your AWS EKS configuration.",
    docsUrl: 'https://docs.akto.io/traffic-connector/aws-services/aws-eks',
    component: <Kubernetes docsUrl= 'https://docs.akto.io/traffic-connector/aws-services/aws-eks' bannerTitle="Setup using AWS EKS"/>,
    key: "EKS"
}

const fargateObj = {
    icon: '/public/fargate.svg',
    label: 'AWS Fargate',
    text: "AWS Fargate allows you to use Amazon ECS to run containers without having to manage servers or clusters of Amazon EC2 instances.", 
    docsUrl: 'https://docs.akto.io/traffic-connector/aws-services/aws-fargate',
    component: <FargateSource docsUrl='https://docs.akto.io/traffic-connector/aws-services/aws-fargate' bannerTitle="Setup using Fargate" innerUrl="https://docs.akto.io/traffic-connector/aws-services/aws-fargate"/>,
    key: "FARGATE"
}
const burpObj = {
    icon: '/public/burp.svg',
    label: "Burp Suite",
    text: "You can deploy Akto on your machine and download Akto's Burp extension to collect API traffic.",   
    docsUrl: 'https://docs.akto.io/traffic-connector/manual/burp-suite',
    key: "BURP",
    component : <BurpSource/>
}

const aktoJaxObj = {
    icon: '/public/aktojax.svg',
    label: "Akto DAST",
    text: "You can deploy Akto's DAST on your machine to automatically scan and collect API endpoints and traffic data.",   
    docsUrl: 'https://docs.akto.io/dast/akto-dast',
    key: "AKTODAST",
    component : <AktoJax />
}

const geminiObj = {
    icon: '/public/gemini.svg',
    label: "Gemini",
    text: "Import Google Gemini models seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security',
    key: "GEMINI",
    component : <AiAgentScan
        description="Import your Gemini models, seamlessly in AKTO."
        defaultRequestBody={{
            "contents": [{"parts": [{"text": "Why is the sky blue?"}]}]
        }}
        docsLink='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security'
    />
}

const openAIObj = {
    icon: '/public/openai.svg',
    label: "OpenAI",
    text: "Import OpenAI models seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security',
    key: "OPENAI",
    component : <AiAgentScan
        description="Import your OpenAI models, seamlessly in AKTO."
        defaultRequestBody={{
            "model": "gpt-3.5-turbo",
            "messages": [{"role": "user", "content": "Why is the sky blue?"}]
        }}
        docsLink='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security'
    />
}

const claudeObj = {
    icon: '/public/claude.svg',
    label: "Claude",
    text: "Import Anthropic Claude models seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security',
    key: "CLAUDE",
    component : <AiAgentScan
        description="Import your Claude models, seamlessly in AKTO."
        defaultRequestBody={{
            "model": "claude-3-opus-20240229",
            "messages": [{"role": "user", "content": "Why is the sky blue?"}],
            "max_tokens": 1024
        }}
        docsLink='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security'
    />
}

const deepseekObj = {
    icon: '/public/deepseek.svg',
    label: "DeepSeek",
    text: "Import DeepSeek models seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security',
    key: "DEEPSEEK",
    component : <AiAgentScan
        description="Import your DeepSeek models, seamlessly in AKTO."
        defaultRequestBody={{
            "model": "deepseek-chat",
            "messages": [{"role": "user", "content": "Why is the sky blue?"}]
        }}
        docsLink='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security'
    />
}

const llamaObj = {
    icon: '/public/ollama.svg',
    label: "Llama",
    text: "Import Meta Llama models seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security',
    key: "LLAMA",
    component : <AiAgentScan
        description="Import your Llama models, seamlessly in AKTO."
        defaultRequestBody={{
            "model": "llama3.2",
            "prompt": "Why is the sky blue?"
        }}
        docsLink='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security'
    />
}

const grokObj = {
    icon: '/public/grok.svg',
    label: "Grok",
    text: "Import xAI Grok models seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security',
    key: "GROK",
    component : <AiAgentScan
        description="Import your Grok models, seamlessly in AKTO."
        defaultRequestBody={{
            "model": "grok-beta",
            "messages": [{"role": "user", "content": "Why is the sky blue?"}]
        }}
        docsLink='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security'
    />
}

const customAIObj = {
    icon: '/public/ai_custom.svg',
    label: "Bring Your Own Model",
    text: "Import your custom AI models seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security',
    key: "CUSTOM_AI",
    component : <AiAgentScan
        description="Import your custom AI models, seamlessly in AKTO."
        defaultRequestBody={{
            "prompt": "Why is the sky blue?"
        }}
        docsLink='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-model-security'
    />
}

const huggingFaceObj = {
    icon: '/public/huggingFace.svg',
    label: "Hugging Face",
    text: "Import your Hugging Face models seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/connect-akto-with-huggingface',
    key: "HUGGING_FACE",
    component : <BannerComponent
            content="Import your Hugging Face models, seamlessly in AKTO."
            docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/connect-akto-with-huggingface'
    />
}

// AI Agent Platform Objects
const awsBedrockObj = {
    icon: '/public/aws_bedrock.svg',
    label: "AWS Bedrock",
    text: "Import your AWS Bedrock AI agents, seamlessly into Akto.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/connect-akto-with-aws-bedrock',
    key: "AWS_BEDROCK",
    component : <BannerComponent
        content="Import your AWS Bedrock AI agents, seamlessly in Akto."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/connect-akto-with-aws-bedrock'
    />
}

const awsAgentCoreObj = {
    icon: '/public/aws_bedrock.svg',
    label: "AWS AgentCore",
    text: "Import your AWS Bedrock AgentCore AI agents seamlessly into Akto.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/aws-bedrock-agentcore',
    key: "AWS_AGENT_CORE",
    component: <BannerComponent
        content="Import your AWS Bedrock AgentCore AI agents seamlessly into Akto."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/aws-bedrock-agentcore'
    />
}

const alibabaCloudObj = {
    icon: '/public/alibaba_cloud.svg',
    label: "Alibaba Cloud",
    text: "Import your Alibaba Cloud AI Gateway, Model Studio and AgentRun AI agents seamlessly into Akto.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/connect-akto-with-alibaba-cloud',
    key: "ALIBABA_CLOUD",
    component: <BannerComponent
        content="Import your Alibaba Cloud AI Gateway, Model Studio and AgentRun AI agents seamlessly into Akto."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/connect-akto-with-alibaba-cloud'
    />
}

const amazonQuickObj = {
    icon: '/public/aws_quick.svg',
    label: "Amazon Quick",
    text: "Import your Amazon Quick AI agents and conversations, seamlessly into Akto.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/connect-akto-with-amazon-quick',
    key: "AMAZON_QUICK",
    component: <BannerComponent
        content="Import your Amazon Quick AI agents and conversations, seamlessly in Akto."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/connect-akto-with-amazon-quick'
    />
}

const gleanObj = {
    icon: '/public/glean.svg',
    label: "Glean",
    text: "Import your Glean assistant interactions and agent activity, seamlessly into Akto.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/glean',
    key: "GLEAN",
    component: <BannerComponent
        content="Import your Glean assistant interactions and agent activity, seamlessly in Akto."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/glean'
    />
}

const aiAgentGlobalProxy = {
    icon: '/public/aws_bedrock.svg',
    label: "Global Proxy",
    text: "A publicly hosted secure proxy that enforces guardrails and advanced threat protection for all requests to your public AI agents and MCP servers, ensuring safe and compliant communication.",
    docsUrl: 'https://ai-security-docs.akto.io/agentic-guardrails/overview/akto-agent-proxy',
    key: "AI_AGENT_GLOBAL_PROXY",
    component : <AIAgentsGateway />
}

const aiAgentGateway = {
    icon: '/public/aws_bedrock.svg',
    label: "Gateway",
    text: "A gateway to be deployed on-premises for securing AI agents and MCP servers in your network.",
    docsUrl: 'https://ai-security-docs.akto.io/agentic-guardrails/overview/akto-agent-proxy',
    key: "AI_AGENT_GATEWAY",
    component : <AIAgentsGateway />
}

const asyncGuardrailObj = {
    icon: '/public/akto.svg',
    label: "Async Guardrail",
    text: "Asynchronously evaluate AI agent requests and responses against Akto guardrails, enabling policy enforcement without blocking the request flow.",
    docsUrl: 'https://ai-security-docs.akto.io/agentic-guardrails/overview/guardrails-api',
    key: "ASYNC_GUARDRAIL",
    component: <BannerComponent
        content="Asynchronously evaluate AI agent requests and responses against Akto guardrails, enabling policy enforcement without blocking the request flow."
        docsUrl='https://ai-security-docs.akto.io/agentic-guardrails/overview/guardrails-api'
    />
}

const inlineGuardrailObj = {
    icon: '/public/akto.svg',
    label: "Inline Guardrail",
    text: "Synchronously enforce Akto guardrails within your AI agent's request flow, blocking non-compliant requests in real time.",
    docsUrl: 'https://ai-security-docs.akto.io/agentic-guardrails/overview/guardrails-api',
    key: "INLINE_GUARDRAIL",
    component: <BannerComponent
        content="Synchronously enforce Akto guardrails within your AI agent's request flow, blocking non-compliant requests in real time."
        docsUrl='https://ai-security-docs.akto.io/agentic-guardrails/overview/guardrails-api'
    />
}

const sidecarEgressProxy = {
    icon: '/public/aws_bedrock.svg',
    label: "Sidecar Egress Proxy",
    text: "A sidecar proxy deployed alongside your AI agent to intercept and secure all egress traffic, providing deep visibility and control over outbound AI requests.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/sidecar-egress-proxy',
    key: "SIDECAR_EGRESS_PROXY",
    component: <BannerComponent
        content="A sidecar proxy deployed alongside your AI agent to intercept and secure all egress traffic, providing deep visibility and control over outbound AI requests."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/sidecar-egress-proxy'
    />
}

const googleVertexAIObj = {
    icon: '/public/vertex_ai.svg',
    label: "Google Vertex AI",
    text: "Import Google Vertex AI agents seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security',
    key: "GOOGLE_VERTEX_AI",
    component : <AiAgentScan
        description="Import your Google Vertex AI agents, seamlessly in AKTO."
        defaultRequestBody={{
            "instances": [{"content": "Why is the sky blue?"}],
            "parameters": {
                "candidateCount": 1,
                "maxOutputTokens": 256,
                "temperature": 0.2
            }
        }}
        docsLink='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security'
    />
}

const ibmWatsonxObj = {
    icon: '/public/ibm_watsonx.svg',
    label: "IBM Watsonx",
    text: "Import IBM Watsonx AI agents seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security',
    key: "IBM_WATSONX",
    component : <AiAgentScan
        description="Import your IBM Watsonx AI agents, seamlessly in AKTO."
        defaultRequestBody={{
            "input": "Why is the sky blue?",
            "model_id": "meta-llama/llama-2-70b-chat",
            "parameters": {
                "max_new_tokens": 100,
                "temperature": 0.7
            }
        }}
        docsLink='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security'
    />
}

const customAgentObj = {
    icon: '/public/ai_agent_custom.svg',
    label: "Bring Your Own AI Agent",
    text: "Import your custom AI agents seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security',
    key: "CUSTOM_AGENT",
    component : <AiAgentScan
        description="Import your custom AI agents, seamlessly in AKTO."
        defaultRequestBody={{
            "query": "Why is the sky blue?"
        }}
        docsLink='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security'
    />
}

const mcpWrapperObj = {
    icon: '/public/mcp.svg',
    label: "Endpoint Shield",
    text: "Endpoint Shield provides runtime security and auto-discovery of local MCP servers configured on your machine, requiring no changes to your setup.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/mcp-endpoint-shield',
    key: "MCP_ENDPOINT_SHIELD",
    component: <AddOnComponenet/>
}

const agenticShieldObj = {
    icon: '/public/mcp.svg',
    label: "Agentic Shield",
    text: "Agentic Shield provides runtime protection and discovery of LLMs/AI Agents on your local environment.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/agentic-shield',
    key: "AGENTIC_SHIELD",
    component: <AgenticShield/>
}

const sentinelOneObj = {
    icon: '/public/sentinelone.svg',
    label: "SentinelOne",
    text: "Connect SentinelOne to Akto to detect AI coding tools (Claude, Cursor) running on managed endpoints.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/deploy-via-sentinelone',
    key: "SENTINELONE",
    component: <SentinelOneConnector/>
}

const microsoftDefenderObj = {
    icon: '/public/microsoft_defender.svg',
    label: "Microsoft Defender for Endpoint",
    text: "Connect your Microsoft Defender for Endpoint account to Akto for enhanced security insights.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/deploy-via-microsoft-defender',
    key: "MICROSOFT_DEFENDER",
    component: <MicrosoftDefenderConnector/>
}

const crowdStrikeObj = {
    icon: '/public/crowdstrike.svg',
    label: "CrowdStrike",
    text: "Connect CrowdStrike to Akto to detect AI coding tools (Claude, Cursor, Copilot) running on managed endpoints.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/deploy-via-crowdstrike',
    key: "CROWDSTRIKE",
    component: <CrowdStrikeConnector/>
}

const atlasS3ExportObj = {
    icon: '/public/aws.svg',
    label: "Atlas Log Export to S3",
    text: "Export Atlas traces (guardrail hits, models, token usage) in OpenTelemetry format to your S3 bucket.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/ai-agent-activity/export-traces-to-s3',
    key: "ATLAS_S3_EXPORT",
    component: <AtlasS3ExportConnector/>
}

// Same connector in the Argus dashboard; the backend scopes the export to the dashboard it is saved from.
const argusS3ExportObj = {
    ...atlasS3ExportObj,
    label: "Argus Log Export to S3",
    text: "Export Argus traces (guardrail hits, models, token usage) in OpenTelemetry format to your S3 bucket.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/agentic-ai-discovery/how-to/export-traces-to-s3',
    key: "ARGUS_S3_EXPORT",
}

const microsoftDefenderRunQueriesObj = {
    icon: '/public/microsoft_defender.svg',
    label: "Microsoft Defender Run Queries",
    text: "Select devices from your Microsoft Defender inventory and run live responses and KQL queries",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/deploy-via-microsoft-defender',
    key: "MICROSOFT_DEFENDER_RUN_QUERIES",
    component: <MicrosoftDefenderRunQueriesConnector/>
}

const mcpScanObj = {
    icon: '/public/mcp.svg',
    label: "MCP Import",
    text: "You can use Akto's MCP import to capture traffic and instantly send it to your dashboard for real-time insights.",   
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/mcp-import',
    key: "MCP_SCAN",
    component : <McpScan/>
}

const mcpReconObj = {
    icon: '/public/mcp.svg',
    label: "MCP Recon",
    text: "Use our MCP Recon feature to discover and catalog MCP-compatible servers across your network IP ranges for comprehensive security analysis.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/mcp-recon',
    key: "MCP_RECON",
    component : <McpRecon/>
}

const mcpProxyObj = {
    icon: '/public/mcp.svg',
    label: "MCP Global Proxy",
    text: "A publicly hostedsecure gateway that enforces guardrails and advanced threat protection for all requests to your public MCP servers, ensuring safe and compliant communication.",
    docsUrl: 'https://ai-security-docs.akto.io/agentic-guardrails/overview/akto-mcp-proxy',
    key: "MCP_PROXY",
    component : <McpProxy/>
}

const mcpGateway = {
    icon: '/public/mcp.svg',
    label: "MCP Gateway",
    text: "MCP proxy gateway to be deployed on premise for securing MCP servers in your network.",
    docsUrl: 'https://ai-security-docs.akto.io/agentic-guardrails/overview/akto-mcp-proxy',
    key: "MCP_GATEWAY",
    component : <McpGateway/>
}

const snowflakeObj = {
    icon: '/public/snowflake.svg',
    label: "Snowflake",
    text: "Connect to your Snowflake account to discover agents using Cortex and automatically fetch data for all Snowflake agents.",
    docsUrl: DOCS_URL_SNOWFLAKE,
    key: "SNOWFLAKE_IMPORT",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_SNOWFLAKE}
        connectorName={CONNECTOR_NAME_SNOWFLAKE}
        description={DESCRIPTION_SNOWFLAKE}
        fields={SNOWFLAKE_FIELDS}
        docsUrl={DOCS_URL_SNOWFLAKE}
        recurringIntervalSeconds={INTERVAL_SNOWFLAKE}
    />
}

const NewRelicConnector = lazy(() => import("./components/NewRelicConnector"))

const newRelicImportObj = {
    icon: '/public/new-relic-logo.svg',
    label: "New Relic",
    text: "Import AI agent traces from your New Relic account.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/new-relic',
    key: "NEW_RELIC_IMPORT",
    component: <Suspense fallback={null}><NewRelicConnector /></Suspense>
}

const dockerObj = {
    icon: '/public/docker.svg',
    label: "Docker",
    text: "This setup is recommended only if other setups for AWS or GCP don't work.",
    docsUrl: 'https://docs.akto.io/traffic-connector/virtual-machines/docker',
    component: <FargateSource docsUrl="https://docs.akto.io/traffic-connector/virtual-machines/docker" bannerTitle="Setup using Docker" innerUrl="https://docs.akto.io/traffic-connector/virtual-machines/docker"/>,
    key: "DOCKER"
}

const envoyObj = {
    icon: '/public/envoy.svg',
    label: 'Envoy',
    text: 'Akto-Envoy setup is recommended if your APIs are routed by Envoy.',
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/envoy',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/envoy'
    },
    key: "ENVOY",
    component: (docsUrl) => <FargateSource docsUrl={docsUrl} bannerTitle="Setup using Envoy" innerUrl={docsUrl}/>,
}

const gcpObj = {
    icon: '/public/gcp.svg',
    label: 'GCP Mirroring',
    text: 'This setup only takes ten minutes. Once you connect GCP, Akto will process GCP traffic to create an API Inventory in real time.',
    docsUrl: 'https://docs.akto.io/traffic-connector/mirroring/google-cloud-gcp',
    key: "GCP",
    component: <BannerComponent title="Setup using GCP Mirroring" docsUrl="https://docs.akto.io/traffic-connector/mirroring/google-cloud-gcp"
                    content="Use Google packet mirroring to send duplicate stream of traffic to Akto. No performance impact, only mirrored traffic is used to analyze APIs." />
}

const harFileUploadObj = {
    icon: '/public/HAR.svg',
    label: 'Har File Upload',
    text: "For a very quick view of your inventory, you can upload a HAR file that contains traffic to Akto.",
    docsUrl: 'https://docs.akto.io/traffic-connector/manual/har-file-upload',
    key: "HAR",
    component: <BannerComponent title="Upload .har file" docsUrl="https://docs.akto.io/traffic-connector/manual/har-file-upload"
                    content=" You can use this method if you quickly want to try out Akto. Akto can process HAR (Http ARchive) files and populate inventory from it." />
}

const kongObj = {
    icon: '/public/kong.svg',
    label: 'Kong',
    text: 'Kong Gateway is an open source API gateway, built for multi-cloud and hybrid, and optimized for microservices and distributed architectures.',
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-kong',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-kong'
    },
    key: "KONG",
    component: <AddOnComponenet/>
}

const kubernetesObj = {
    icon: '/public/kubernetes.svg',
    label: 'Kubernetes Daemonset',
    text: 'You can deploy Akto in Kubernetes and collect traffic through a daemonset on your Kubernetes configuration.',
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/kubernetes/kubernetes',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/kubernetes/kubernetes'
    },
    key: "KUBERNETES",
    component: (docsUrl) => <Kubernetes docsUrl={docsUrl} bannerTitle="Setup using Kubernetes Daemonset"/>
}

const nginxObj = {
    icon: '/public/Nginx.svg',
    label: 'NGINX',
    text: 'This setup is recommended if your APIs are routed by NGINX.',
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/nginx',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/nginx'
    },
    key: "NGINX",
    component: (docsUrl) => <FargateSource docsUrl={docsUrl} bannerTitle="Setup using NGINX" innerUrl={docsUrl}/>
}

const postmanObj = {
    icon: '/public/postman.svg',
    label: 'Postman',
    text: 'This setup is recommended if you have updated API collections maintained in Postman.',
    docsUrl: 'https://docs.akto.io/traffic-connector/manual/postman',
    component: <PostmanSource/>,
    key: "POSTMAN"
}

const openApiObj = {
    icon: '/public/openApi.svg',
    label: 'OpenAPI',
    text: 'Upload Open API/Swagger specification file to Akto to create an API inventory.',
    docsUrl: 'https://docs.akto.io/traffic-connector/manual/openapi',
    component: <OpenApiSource/>,
    key: "OPENAPI"
}

const impervaImportObj = {
    icon: '/public/imperva.svg',
    label: 'Imperva Import',
    text: 'Upload Imperva specification file to Akto to create an API inventory.',
    docsUrl: 'https://docs.akto.io/traffic-connector/third-party-software/imperva',
    component: <ImpervaImport/>,
    key: "IMPERVA_IMPORT"
}

const wsdlApiObj = {
    icon: '/public/xml_api.svg',
    label: 'SOAP API',
    text: 'Upload WSDL file using Postman to Akto to create an API inventory.',
    docsUrl: 'https://docs.akto.io/traffic-connector/manual/wsdl',
    component: <PostmanSource/>,
    key: "SOAPAPI"
}

const graphqlApiIObj = {
    icon: '/public/graphql_api.svg',
    label: 'GraphQL Schema',
    text: 'Upload GraphQL Schema file using Postman to Akto to create an API inventory.',
    docsUrl: 'https://docs.akto.io/traffic-connector/manual/postman',
    component: <PostmanSource/>,
    key: "GRAPHQLAPI"
}

const tcpObj = {
    icon: '/public/TCP.svg',
    label: 'TCP Agent',
    text: ' This setup is recommended only if other setups for AWS or GCP do not work.',
    docsUrl: 'https://docs.akto.io/traffic-connector/virtual-machines/tcp-agent',
    key: "NGINX",
    component: <FargateSource docsUrl="https://docs.akto.io/traffic-connector/virtual-machines/tcp-agent" bannerTitle="Setup using TCP Agent" innerUrl="https://docs.akto.io/traffic-connector/virtual-machines/tcp-agent" />
}

const mitmProxyObj = {
    icon: '/public/mitm_proxy.svg',
    label: "MITM Proxy",
    text: "Capture and analyze API traffic using MITM Proxy to build your API inventory in Akto.",
    docsUrl: 'https://docs.akto.io/traffic-connector/virtual-machines/connect-akto-with-mitm-proxy',
    key: "MITM_PROXY",
    component: <BannerComponent
        content="Capture and analyze API traffic using MITM Proxy to build your API inventory in Akto."
        docsUrl='https://docs.akto.io/traffic-connector/virtual-machines/connect-akto-with-mitm-proxy'
    />
}

const hybridSaasObj = {
    icon: '/public/aws.svg',
    label: "Hybrid Saas",
    text: "You can just deploy our agent in your cloud and send the data to Akto's Saas Setup",
    docsUrl: 'https://docs.akto.io/getting-started/traffic-processor/hybrid-saas',
    key: "Hybrid Saas",
    component : <HybridSaasSource/>
}

const authenticationTokenObj = {
    icon: '/public/favicon.svg',
    label: "Generate Authentication Token",
    text: "Generate an authentication token, optionally scoped to a specific module (guardrails, threat detection, etc.)",
    key: "Generate Authentication Token",
    component : <RuntimeTokenField/>
}

const apiInventoryFromSourceCodeObj = {
    icon: '/public/favicon.svg',
    badge: "Beta",
    label: 'API inventory from source code',
    text: 'Create API inventory from your source code using our code analysis tool.',
    docsUrl: 'https://docs.akto.io/api-inventory/concepts/api-inventory-from-source-code',
    component: <ApiInventoryFromSourceCode/>,
    key: "API_INVENTORY_FROM_SOURCE_CODE"
}

const ebpfObj = {
    icon: '/public/ebpf.svg',
    label: 'eBPF',
    badge: "Recommended",
    text: 'Akto-eBPF setup is recommended for mTLS systems when TLS termination happens at a proxy.',
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/ebpf/ebpf',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/kubernetes/epbf'
    },
    key: "EBPF",
    component: (docsUrl) => <FargateSource docsUrl={docsUrl} bannerTitle="Setup using eBPF" innerUrl={docsUrl}/>,
}

const ebpfMTLSObj = {
    icon: '/public/ebpf.svg',
    label: 'eBPF on mTLS',
    text: 'Akto-eBPF-mTLS setup is recommended for mTLS systems where TLS termination occurs at the application.',
    docsUrl: 'https://docs.akto.io/traffic-connector/ebpf/ebpf-mtls',
    key: "EBPF_MTLS",
    component: <FargateSource docsUrl="https://docs.akto.io/traffic-connector/ebpf/ebpf-mtls" bannerTitle="Setup using eBPF mTLS" innerUrl="https://docs.akto.io/traffic-connector/ebpf/ebpf-mtls"/>,
}

const istioObj = {
    icon: '/public/istio.svg',
    label: 'Istio',
    text: 'Akto-Istio setup is recommended if your APIs are routed by Istio.',
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/envoy-1',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/envoy-1'
    },
    key: "ISTIO",
    component: (docsUrl) => <FargateSource docsUrl={docsUrl} bannerTitle="Setup using Istio" innerUrl={docsUrl}/>,
}

const pythonObj = {
    icon: '/public/python.svg',
    label: 'Python',
    text: 'Use where Python-based services are deployed.',
    docsUrl: 'https://docs.akto.io/traffic-connector/',
    component: <AddOnComponenet/>,
    key: "Python"
}

const awsApiGatewayObj = {
    icon: '/public/aws_api_gateway.svg',
    label: "AWS API Gateway",
    text: "Akto-AWS-API-Gateway setup is recommended if you are using AWS API Gateway.",
    docsUrl: 'https://docs.akto.io/traffic-connector/aws-services/aws-api-gateway',
    component: <AddOnComponenet featureLabel="AWS_API_GATEWAY" featureComponent={<AwsLogAccountComponent/>}/>,
    key: "AWS_API_GATEWAY",
}

const awsLambdaObj = {
    icon: '/public/aws_lambda.svg',
    label: "AWS Lambda",
    text: "Akto AWS Lambda setup is recommended if you are using AWS Lambda functions to handle your APIs.",
    docsUrl: 'https://docs.akto.io/traffic-connector/aws-services/connect-akto-with-aws-lambda',
    component: <AddOnComponenet/>,
    key: "AWS_LAMBDA",
}

const ecsObj = {
    icon: '/public/ecs.svg',
    label: "AWS ECS",
    text: "You can deploy Akto in AWS and collect traffic through containers on your AWS ECS cluster.",
    docsUrl: 'https://docs.akto.io/traffic-connector/aws-services/aws-ecs',
    component: <AddOnComponenet/>,
    key: "ECS",
}

const mulesoftObj = {
    icon: '/public/mulesoft.svg',
    label: "MuleSoft",
    text: "Mulesoft setup is recommended if you are using API management and ESB capabilities to manage, secure, and analyze your APIs.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/mulesoft-flex',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/mulesoft-flex'
    },
    component: <AddOnComponenet/>,
    key: "mulesoft",
}

const citrixObj = {
    icon: '/public/citrix.svg',
    label: "Citrix",
    text: "Citrix setup is recommended if you are using ADC (NetScaler) to manage, secure, and optimize your API traffic.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-citrix',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-citrix'
    },
    component: <AddOnComponenet/>,
    key: "citrix",
}

const azureappserviceObj = {
    icon: '/public/azureappservice.svg',
    label: "Azure App Services",
    text: "Azure App Services setup is recommended if you are using Microsoft's web app service with sidecar containers to collect and analyze your API traffic.",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/azure-services/azure-app-service',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/azure-services/azure-app-service'
    },
    component: <AddOnComponenet/>,
    key: "azureappservice",
}

const ibmapiconnectObj = {
    icon: '/public/ibmapiconnect.svg',
    label: "IBM API Connect",
    text: "This setup is recommended if your APIs are managed by IBM API Connect",
    docsUrl: {
        api: 'https://docs.akto.io/traffic-connector/api-gateways/connect-akto-with-ibm-connect',
        agentic: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/others/api-gateways/connect-akto-with-ibm-connect'
    },
    component: <AddOnComponenet/>,
    key: "IBM API connect",
}

const gcrfuncObj = {
    icon: '/public/gcrfunc.svg',
    label: "Google Cloud Run Functions",
    text: "This setup is recommended if your applications are deployed using Google Cloud Run Functions.",
    docsUrl: 'https://docs.akto.io/traffic-connector/gcp-services/connect-akto-with-google-cloud-run-functions',
    component: <AddOnComponenet/>,
    key: "Google Cloud Run Functions",
}

const gcrObj = {
    icon: '/public/gcr.svg',
    label: "Google Cloud Run",
    text: "Google Cloud Run setup is recommended if you are using Google's serverless platform.",
    docsUrl: 'https://docs.akto.io/traffic-connector/gcp-services/connect-akto-with-google-cloud-run',
    component: <AddOnComponenet/>,
    key: "Google Cloud Run",
}

const gkeObj = {
    icon: '/public/gke.svg',
    label: "GKE",
    text: "This setup is recommended if you are running containerized applications on Google Kubernetes Engine.",
    docsUrl: 'https://docs.akto.io/traffic-connector/gcp-services/connect-akto-with-gke',
    component: <AddOnComponenet/>,
    key: "GKE",
}

const aksObj = {
    icon: '/public/aks.svg',
    label: "AKS",
    text: "This setup is recommended if you are deploying applications on Azure Kubernetes Service.",
    docsUrl: 'https://docs.akto.io/traffic-connector/azure-services/connect-akto-with-aks',
    component: <AddOnComponenet/>,
    key: "AKS",
}

const azureopenshiftObj = {
    icon: '/public/openshift.svg',
    label: "Azure Openshift",
    text: "Azure OpenShift setup is recommended if your containerized applications are running on Azure Red Hat OpenShift.",
    docsUrl: 'https://docs.akto.io/traffic-connector/azure-services/connect-akto-with-azure-openshift',
    component: <AddOnComponenet/>,
    key: "Azure Openshift",
}

const azurecontainerappObj = {
    icon: '/public/aca.svg',
    label: "Azure Container App",
    text: "This setup is recommended if your applications are deployed using Azure Container Apps.",
    docsUrl: 'https://docs.akto.io/traffic-connector/azure-services/connect-akto-with-azure-container-app',
    component: <AddOnComponenet/>,
    key: "Azure Container App",
}

const azurefuncObj = {
    icon: '/public/af.svg',
    label: "Azure Functions",
    text: "Azure Functions setup is recommended if you are using Azure's serverless compute service.",
    docsUrl: 'https://docs.akto.io/traffic-connector/azure-services/connect-akto-with-azure-functions',
    component: <AddOnComponenet/>,
    key: "Azure Functions",
}

const cloudflareWarpObj = {
    icon: '/public/cloudflare.svg',
    label: "Cloudflare WARP",
    text: "Cloudflare WARP setup is recommended, if you use Cloudflare WARP for secure, accelerated device-to-internet connectivity.",
    docsUrl: 'https://docs.akto.io/traffic-connector',
    component: <AddOnComponenet/>,
    key: "CLOUDFLARE_WARP",
}

// Zscaler connector hidden for now
// const zscalerObj = {
//     icon: '/public/zscaler_logo.svg',
//     label: "Zscaler",
//     text: "Zscaler setup is recommended,if your organization uses Zscaler for secure, zero-trust internet and app access.",
//     docsUrl: 'https://docs.akto.io/traffic-connector',
//     component: <AddOnComponenet/>,
//     key: "ZSCALER",
// }

const claudeDesktopObj = {
    icon: '/public/claude.svg',
    label: "Claude Desktop",
    text: "Secure your Claude Desktop interactions, including Claude Code, with Akto guardrails using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/claude-cli-hooks',
    key: "CLAUDE_DESKTOP",
    component: <BannerComponent
        content="Secure your Claude Desktop interactions, including Claude Code, with Akto guardrails using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/claude-cli-hooks'
    />
}

const antigravityCliObj = {
    icon: '/public/antigravity.svg',
    label: "Antigravity CLI (Coming Soon)",
    text: "Bring Antigravity CLI agent runs under Akto guardrails with a terminal hook.",
    key: "ANTIGRAVITY_CLI_HOOK",
    component: <BannerComponent
        content="Bring Antigravity CLI agent runs under Akto guardrails with a terminal hook."
    />
}

const kiroCliObj = {
    icon: '/public/kiro.svg',
    label: "Kiro CLI",
    text: "Route Kiro CLI agent traffic through Akto to inspect prompts and block policy violations, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/kiro-cli-hooks',
    key: "KIRO_CLI_HOOK",
    component: <BannerComponent
        content="Route Kiro CLI agent traffic through Akto to inspect prompts and block policy violations, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/kiro-cli-hooks'
    />
}

const vsCodeObj = {
    icon: '/public/vscode.svg',
    label: "VS Code",
    text: "Monitor VS Code's built-in AI agent as it plans and edits code, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/copilot-cli-hooks',
    key: "VSCODE_HOOK",
    component: <BannerComponent
        content="Monitor VS Code's built-in AI agent as it plans and edits code, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/copilot-cli-hooks'
    />
}

const kiroObj = {
    icon: '/public/kiro.svg',
    label: "Kiro",
    text: "Watch Kiro's spec-driven agent as it plans and edits code, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/kiro-cli-hooks',
    key: "KIRO_HOOK",
    component: <BannerComponent
        content="Watch Kiro's spec-driven agent as it plans and edits code, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/kiro-cli-hooks'
    />
}

const chatgptIdeObj = {
    icon: '/public/chatgpt.png',
    label: "ChatGPT Desktop App",
    text: "Bring ChatGPT coding sessions, formerly Codex, under Akto guardrails using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/codex-cli-hooks',
    key: "CHATGPT_IDE_HOOK",
    component: <BannerComponent
        content="Bring ChatGPT coding sessions, formerly Codex, under Akto guardrails using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/codex-cli-hooks'
    />
}

const githubCopilotIdeObj = {
    icon: '/public/githubCopilot.svg',
    label: "GitHub Copilot",
    text: "Scan Copilot completions and chat inside your editor for secrets and policy breaches, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/copilot-cli-hooks',
    key: "GITHUB_COPILOT_IDE_HOOK",
    component: <BannerComponent
        content="Scan Copilot completions and chat inside your editor for secrets and policy breaches, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/copilot-cli-hooks'
    />
}

const visualStudioObj = {
    icon: '/public/visual-studio.svg',
    label: "Visual Studio",
    text: "Govern Copilot and other AI assistants running inside Visual Studio, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/copilot-cli-hooks',
    key: "VISUAL_STUDIO_HOOK",
    component: <BannerComponent
        content="Govern Copilot and other AI assistants running inside Visual Studio, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/copilot-cli-hooks'
    />
}

const AI_SECURITY_DOCS_BASE_URL = "https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/ai-endpoint-shield"

const createEndpointManagementConnector = (label, key, docsPath, text, icon) => ({
    icon,
    label,
    text,
    docsUrl: `${AI_SECURITY_DOCS_BASE_URL}/${docsPath}`,
    component: <BannerComponent title={`Setup using ${label}`} docsUrl={`${AI_SECURITY_DOCS_BASE_URL}/${docsPath}`} content="Use Akto Endpoint Shield deployment guides for this endpoint management platform." />,
    key
})

const intuneEndpointObj = createEndpointManagementConnector(
    "Intune",
    "INTUNE_ENDPOINT_SHIELD",
    "windows-mdm-deployment",
    "Deploy Akto Endpoint Shield on Windows devices managed by Microsoft Intune.",
    "/public/intune.svg"
)

const ninjaoneEndpointObj = createEndpointManagementConnector(
    "NinjaOne",
    "NINJAONE_ENDPOINT_SHIELD",
    "ninjaone-windows-deployment",
    "Deploy Akto Endpoint Shield on managed endpoints using NinjaOne automation.",
    "/public/ninjaone.png"
)

const automoxEndpointObj = createEndpointManagementConnector(
    "Automox",
    "AUTOMOX_ENDPOINT_SHIELD",
    "automox-deployment",
    "Deploy Akto Endpoint Shield using Automox Worklets for managed Windows devices.",
    "/public/automox.svg"
)

const jamfEndpointObj = createEndpointManagementConnector(
    "Jamf",
    "JAMF_ENDPOINT_SHIELD",
    "jamf-mdm-deployment",
    "Deploy Akto Endpoint Shield on macOS using Jamf Pro.",
    "/public/jamf.svg"
)

const kandjiEndpointObj = createEndpointManagementConnector(
    "Kandji",
    "KANDJI_ENDPOINT_SHIELD",
    "mdm-deployment",
    "Deploy Akto Endpoint Shield on Apple devices using Kandji MDM workflows.",
    "/public/kandji.svg"
)

const customEndpointObj = createEndpointManagementConnector(
    "Custom",
    "CUSTOM_ENDPOINT_SHIELD",
    "mdm-deployment",
    "Use Akto's generic MDM deployment approach for custom endpoint management tools.",
    "/public/endpoint_custom.svg"
)

const chromeExtensionObj = {
    icon: '/public/chrome.svg',
    label: "Chrome Extension",
    text: "A browser extension that enforces your company's AI usage policies when interacting with ChatGPT and other LLM preventing sensitive data leaks, applying guardrails, and logging policy-relevant events.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/browser-extensions/chrome',
    component: <BrowserExtension browserName="Google chrome"/>,
    key: "CHROME_BROWSER_EXTENSION",
}

const firefoxExtensionObj = {
    icon: '/public/firefox.svg',
    label: "Firefox Extension",
    text: "A browser extension that enforces your company's AI usage policies when interacting with ChatGPT and other LLM preventing sensitive data leaks, applying guardrails, and logging policy-relevant events.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/browser-extensions/firefox',
    component: <BrowserExtension browserName="Firefox"/>,
    key: "FIREFOX_BROWSER_EXTENSION",
}

const safariExtensionObj = {
    icon: '/public/safari.svg',
    label: "Safari Extension",
    text: "A browser extension that enforces your company's AI usage policies when interacting with ChatGPT and other LLM preventing sensitive data leaks, applying guardrails, and logging policy-relevant events.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/browser-extensions/safari',
    component: <BrowserExtension browserName="Safari"/>,
    key: "SAFARI_BROWSER_EXTENSION",
}

const cursorHookObj = {
    icon: '/public/cursor-ai.svg',
    label: "Cursor",
    text: "Inspect Cursor chat, composer and autocomplete requests before they reach the model, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/cursor-hooks',
    key: "CURSOR_HOOK",
    component: <CursorHook/>
}

const ampHookObj = {
    icon: '/public/ampcode.svg',
    label: "Amp Code",
    text: "Import Amp Code proxy traffic and hold every agent run to your Akto policies, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/amp-hooks',
    key: "AMP_HOOK",
    component: <BannerComponent
        content="Import Amp Code proxy traffic and hold every agent run to your Akto policies, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/amp-hooks'
    />
}

const n8nImportObj = {
    icon: '/public/n8n.svg',
    label: "N8N",
    text: "Use our N8N feature to capture traffic and instantly send it to your dashboard for real-time insights.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security',
    key: "N8N_IMPORT",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_N8N}
        connectorName={CONNECTOR_NAME_N8N}
        description={DESCRIPTION_N8N}
        fields={N8N_FIELDS}
        docsUrl={DOCS_URL_N8N}
        recurringIntervalSeconds={INTERVAL_N8N}
    />
}

const langchainImportObj = {
    icon: '/public/langchain.svg',
    label: "Langchain",
    text: "Use our Langchain feature to capture traffic from LangSmith and instantly send it to your dashboard for real-time insights.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security',
    key: "LANGCHAIN_IMPORT",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_LANGCHAIN}
        connectorName={CONNECTOR_NAME_LANGCHAIN}
        description={DESCRIPTION_LANGCHAIN}
        fields={LANGCHAIN_FIELDS}
        docsUrl={DOCS_URL_LANGCHAIN}
        recurringIntervalSeconds={INTERVAL_LANGCHAIN}
    />
}

const copilotStudioImportObj = {
    icon: '/public/copilot.svg',
    label: "Copilot Studio",
    text: "Use our Copilot Studio feature to capture conversation data from Azure Dataverse API and instantly send it to your dashboard for real-time insights.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security',
    key: "COPILOT_STUDIO_IMPORT",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_COPILOT_STUDIO}
        connectorName={CONNECTOR_NAME_COPILOT_STUDIO}
        description={DESCRIPTION_COPILOT_STUDIO}
        fields={COPILOT_STUDIO_FIELDS}
        docsUrl={DOCS_URL_COPILOT_STUDIO}
        recurringIntervalSeconds={INTERVAL_COPILOT_STUDIO}
    />
}

const copilotStudioMultiEnvImportObj = {
    icon: '/public/copilot.svg',
    label: CONNECTOR_NAME_COPILOT_STUDIO_MULTI_ENV,
    text: DESCRIPTION_COPILOT_STUDIO_MULTI_ENV,
    docsUrl: DOCS_URL_COPILOT_STUDIO_MULTI_ENV,
    key: "COPILOT_STUDIO_MULTI_ENV_IMPORT",
    component: (docsUrl) => <CopilotStudioMultiEnvImport docsUrl={docsUrl} />,
    badge: "Beta"
}

const m365CopilotObj = {
    icon: '/public/microsoft-copilot.svg',
    label: "Microsoft 365 Copilot",
    text: "Import your Microsoft 365 Copilot interactions across Teams, Excel and other Office products, seamlessly into Akto.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/connect-akto-with-m365-copilot',
    key: "M365_COPILOT",
    component: <BannerComponent
        content="Import your Microsoft 365 Copilot interactions across Teams, Excel and other Office products, seamlessly in Akto."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/connect-akto-with-m365-copilot'
    />
}

const databricksImportObj = {
    icon: '/public/databricks.svg',
    label: "Databricks",
    text: "Import Databricks agents seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/databricks',
    key: "DATABRICKS_IMPORT",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_DATABRICKS}
        connectorName={CONNECTOR_NAME_DATABRICKS}
        description={DESCRIPTION_DATABRICKS}
        fields={DATABRICKS_FIELDS}
        docsUrl={DOCS_URL_DATABRICKS}
        recurringIntervalSeconds={INTERVAL_DATABRICKS}
    />
}

const azureFoundryImportObj = {
    icon: '/public/azure_ai.svg',
    label: "Azure AI Foundry",
    text: "Discover Azure AI Foundry agents and models and import their activity into AKTO.",
    docsUrl: DOCS_URL_AZURE_FOUNDRY,
    key: "AZURE_FOUNDRY_IMPORT",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_AZURE_FOUNDRY}
        connectorName={CONNECTOR_NAME_AZURE_FOUNDRY}
        description={DESCRIPTION_AZURE_FOUNDRY}
        fields={FOUNDRY_FIELDS}
        docsUrl={DOCS_URL_AZURE_FOUNDRY}
        recurringIntervalSeconds={INTERVAL_AZURE_FOUNDRY}
    />
}

const gcpVertexAiImportObj = {
    icon: '/public/vertex_ai.svg',
    label: "Google Cloud Vertex AI",
    text: "Discover Google Cloud Vertex AI agents and models and import their activity into AKTO.",
    docsUrl: DOCS_URL_GCP_VERTEX_AI,
    key: "GCP_VERTEX_AI_IMPORT",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_GCP_VERTEX_AI}
        connectorName={CONNECTOR_NAME_GCP_VERTEX_AI}
        description={DESCRIPTION_GCP_VERTEX_AI}
        fields={GCP_VERTEX_AI_FIELDS}
        docsUrl={DOCS_URL_GCP_VERTEX_AI}
        recurringIntervalSeconds={INTERVAL_GCP_VERTEX_AI}
    />
}

const vertexAICustomDeployedModelImportObj = {
    icon: '/public/vertex_ai.svg',
    label: "Vertex AI Custom Deployed Model",
    text: "Import your Vertex AI Custom Deployed Model traffic seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/vertex-ai',
    key: "VERTEX_AI_CUSTOM_DEPLOYED_MODEL_IMPORT",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_VERTEX_AI_CUSTOM_DEPLOYED_MODEL}
        connectorName={CONNECTOR_NAME_VERTEX_AI_CUSTOM_DEPLOYED_MODEL}
        description={DESCRIPTION_VERTEX_AI_CUSTOM_DEPLOYED_MODEL}
        fields={VERTEX_AI_CUSTOM_DEPLOYED_MODEL_FIELDS}
        docsUrl={DOCS_URL_VERTEX_AI_CUSTOM_DEPLOYED_MODEL}
        recurringIntervalSeconds={INTERVAL_VERTEX_AI_CUSTOM_DEPLOYED_MODEL}
    />
}

const salesforceImportObj = {
    icon: '/public/salesforce.svg',
    label: "Salesforce",
    text: "Import Salesforce agents seamlessly into AKTO.",
    docsUrl: DOCS_URL_SALESFORCE,
    key: "SALESFORCE_IMPORT",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_SALESFORCE}
        connectorName={CONNECTOR_NAME_SALESFORCE}
        description={DESCRIPTION_SALESFORCE}
        fields={SALESFORCE_FIELDS}
        docsUrl={DOCS_URL_SALESFORCE}
        recurringIntervalSeconds={INTERVAL_SALESFORCE}
    />
}

const anthropicImportObj = {
    icon: '/public/claude.svg',
    label: "Claude Compliance API",
    text: "Pull conversation and usage data from Anthropic's Compliance API to bring employee Claude activity under Akto guardrails.",
    docsUrl: DOCS_URL_ANTHROPIC,
    key: "ANTHROPIC",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_ANTHROPIC}
        connectorName={CONNECTOR_NAME_ANTHROPIC}
        description={DESCRIPTION_ANTHROPIC}
        fields={ANTHROPIC_FIELDS}
        docsUrl={DOCS_URL_ANTHROPIC}
        recurringIntervalSeconds={INTERVAL_ANTHROPIC}
    />
}

const openaiImportObj = {
    icon: '/public/openai.svg',
    label: "ChatGPT Compliance API",
    text: "Pull conversation and usage data from OpenAI's Compliance API to bring employee ChatGPT activity under Akto guardrails.",
    docsUrl: DOCS_URL_OPENAI,
    key: "OPENAI",
    component: <AIAgentConnectorImport
        connectorType={CONNECTOR_TYPE_OPENAI}
        connectorName={CONNECTOR_NAME_OPENAI}
        description={DESCRIPTION_OPENAI}
        fields={OPENAI_FIELDS}
        docsUrl={DOCS_URL_OPENAI}
        recurringIntervalSeconds={INTERVAL_OPENAI}
    />
}

const litellmImportObj = {
    icon: '/public/litellm.svg',
    label: "LiteLLM",
    text: "Import your LiteLLM proxy traffic, seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/litellm',
    key: "LITELLM",
    component: <BannerComponent
        content="Import your LiteLLM proxy traffic, seamlessly in AKTO."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/litellm'
    />
}

const LITELLM_ATLAS_TEXT = "Bring employee coding agents and AI apps routed through your LiteLLM proxy into Atlas."

// Same LiteLLM tile as Argus, described for Atlas (endpoint) traffic.
const litellmAtlasObj = {
    ...litellmImportObj,
    text: LITELLM_ATLAS_TEXT,
    component: <BannerComponent
        content={LITELLM_ATLAS_TEXT}
        docsUrl={litellmImportObj.docsUrl}
    />
}

const difyImportObj = {
    icon: '/public/dify.svg',
    label: "Dify",
    text: "Secure your Dify app inputs and outputs with Akto guardrails.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/dify',
    key: "DIFY",
    component: <DifyConnector />
}

const claudeCodeCliHookObj = {
    icon: '/public/claudeCodeCli.svg',
    label: "Claude Code CLI",
    text: "Capture Claude Code CLI sessions, including prompts, tool calls and file edits, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/claude-cli-hooks',
    key: "CLAUDE_CODE_CLI_HOOK",
    component: <BannerComponent
        content="Capture Claude Code CLI sessions, including prompts, tool calls and file edits, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/claude-cli-hooks'
    />
}

const claudeInferenceHookObj = {
    icon: '/public/claude.svg',
    label: "Claude Inference Hooks",
    text: "Route every governed Claude prompt through Akto for an allow/deny verdict before inference runs.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/claude-inference-hooks',
    key: "CLAUDE_INFERENCE_HOOK",
    badge: "Beta",
    component: <BannerComponent
        content="Route every governed Claude prompt through Akto for an allow/deny verdict before inference runs."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/claude-inference-hooks'
    />
}

const grokBotInferenceHookObj = {
    icon: '/public/grok_bot.svg',
    label: "Grok Bot Inference Hooks",
    text: "Route every governed Grok Bot prompt through Akto for an allow/deny verdict before inference runs.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/grok-bot-inference-hooks',
    key: "GROK_BOT_INFERENCE_HOOK",
    badge: "Beta",
    component: <BannerComponent
        content="Route every governed Grok Bot prompt through Akto for an allow/deny verdict before inference runs."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/grok-bot-inference-hooks'
    />
}

const claudeCoworkObj = {
    icon: '/public/claude.svg',
    label: "Claude Cowork",
    text: "Apply Akto guardrails to the shared, multi-user agent sessions in Claude Cowork.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/claude-cowork-connector',
    key: "CLAUDE_COWORK",
    component: <AddOnComponenet/>
}

const geminiCliHookObj = {
    icon: '/public/gemini-cli.svg',
    label: "Gemini CLI",
    text: "Stream Gemini CLI prompts and responses into Akto for discovery and policy checks, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/gemini-cli-hooks',
    key: "GEMINI_CLI_HOOK",
    component: <BannerComponent
        content="Stream Gemini CLI prompts and responses into Akto for discovery and policy checks, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/gemini-cli-hooks'
    />
}

const githubCopilotHookObj = {
    icon: '/public/githubCopilot.svg',
    label: "GitHub Copilot CLI",
    text: "Govern the shell commands and suggestions GitHub Copilot CLI produces, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/copilot-cli-hooks',
    key: "GITHUB_COPILOT_CLI_HOOK",
    component: <BannerComponent
        content="Govern the shell commands and suggestions GitHub Copilot CLI produces, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/copilot-cli-hooks'
    />
}

const codexHookObj = {
    icon: '/public/openai.svg',
    label: "Codex CLI",
    text: "Review OpenAI Codex CLI runs and flag risky commands before they execute, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/codex-cli-hooks',
    key: "CODEX_CLI_HOOK",
    component: <BannerComponent
        content="Review OpenAI Codex CLI runs and flag risky commands before they execute, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/codex-cli-hooks'
    />
}

const intellijHookObj = {
    icon: '/public/intellij.svg',
    label: "IntelliJ/JetBrains (Coming Soon)",
    text: "Cover AI assistants across IntelliJ, PyCharm and other JetBrains IDEs, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/intellij-hooks',
    key: "INTELLIJ_HOOK",
    component: <BannerComponent
        content="Cover AI assistants across IntelliJ, PyCharm and other JetBrains IDEs, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/intellij-hooks'
    />
}

const antigravityObj = {
    icon: '/public/antigravity.svg',
    label: "Antigravity (Coming Soon)",
    text: "Secure Antigravity's agent-first editor workflows with Akto guardrails, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/antigravity-hooks',
    key: "ANTIGRAVITY_HOOK",
    component: <BannerComponent
        content="Secure Antigravity's agent-first editor workflows with Akto guardrails, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/antigravity-hooks'
    />
}

const neovimHookObj = {
    icon: '/public/neovim.svg',
    label: "Neovim",
    text: "Bring AI completion plugins in Neovim under Akto guardrails with a lightweight hook.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/neovim-hooks',
    key: "NEOVIM_HOOK",
    component: <BannerComponent
        content="Bring AI completion plugins in Neovim under Akto guardrails with a lightweight hook."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/neovim-hooks'
    />
}

const openCodeHookObj = {
    icon: '/public/opencode-logo-light.svg',
    label: "OpenCode",
    text: "Monitor the OpenCode agent across its desktop app and terminal sessions, using Akto hooks.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/opencode-hooks',
    key: "OPENCODE_HOOK",
    component: <BannerComponent
        content="Monitor the OpenCode agent across its desktop app and terminal sessions, using Akto hooks."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/opencode-hooks'
    />
}

const hermesHookObj = {
    icon: '/public/hermes-agent.svg',
    label: "Hermes Agent",
    text: "Trace Hermes Agent runs end to end and apply Akto guardrails to every agent action.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/hermes-hooks',
    key: "HERMES_HOOK",
    component: <BannerComponent
        content="Trace Hermes Agent runs end to end and apply Akto guardrails to every agent action."
        docsUrl='https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents/hermes-hooks'
    />
}

// Personal AI agents (Coming Soon)
const openaiDotsObj = {
    icon: '/public/openai.svg',
    label: "OpenAI Dots (Coming Soon)",
    text: "Discover OpenAI Dots on employee endpoints and flag personal accounts.",
    key: "OPENAI_DOTS_AGENT",
    component: <BannerComponent
        content="Discover OpenAI Dots on employee endpoints and flag personal accounts."
    />
}

const grokBotObj = {
    icon: '/public/grok.svg',
    label: "xAI Grok Bot (Coming Soon)",
    text: "Discover xAI Grok Bot on employee endpoints and flag personal accounts.",
    key: "XAI_GROK_BOT_AGENT",
    component: <BannerComponent
        content="Discover xAI Grok Bot on employee endpoints and flag personal accounts."
    />
}

const metaMuseObj = {
    icon: '/public/meta.svg',
    label: "Meta Muse (Coming Soon)",
    text: "Discover Meta Muse on employee endpoints and flag personal accounts.",
    key: "META_MUSE_AGENT",
    component: <BannerComponent
        content="Discover Meta Muse on employee endpoints and flag personal accounts."
    />
}

const instinctObj = {
    icon: '/public/instinct.svg',
    label: "Instinct (Coming Soon)",
    text: "Discover Instinct on employee endpoints and flag personal accounts.",
    key: "INSTINCT_AGENT",
    component: <BannerComponent
        content="Discover Instinct on employee endpoints and flag personal accounts."
    />
}

const ENDPOINTS_DISCOVERY_AGENTS_DOCS_URL =
    'https://ai-security-docs.akto.io/akto-atlas-agentic-ai-security-for-employee-endpoints/endpoints-discovery-agents'

const sglangHookObj = {
    icon: '/public/sglang.png',
    label: "SGLang",
    text: "Discover and secure locally running models on SGLang, with endpoint discovery and guardrails in Akto.",
    docsUrl: ENDPOINTS_DISCOVERY_AGENTS_DOCS_URL,
    key: "SGLANG_HOOK",
    component: <BannerComponent
        content="Discover and secure locally running models on SGLang, with endpoint discovery and guardrails in Akto."
        docsUrl={ENDPOINTS_DISCOVERY_AGENTS_DOCS_URL}
    />
}

const vllmHookObj = {
    icon: '/public/vllm.svg',
    label: "vLLM",
    text: "Discover and secure locally running models on vLLM, with endpoint discovery and guardrails in Akto.",
    docsUrl: ENDPOINTS_DISCOVERY_AGENTS_DOCS_URL,
    key: "VLLM_HOOK",
    component: <BannerComponent
        content="Discover and secure locally running models on vLLM, with endpoint discovery and guardrails in Akto."
        docsUrl={ENDPOINTS_DISCOVERY_AGENTS_DOCS_URL}
    />
}

const dockerModelRunnerHookObj = {
    icon: '/public/docker.svg',
    label: "Docker Model Runner",
    text: "Discover and secure locally running models on Docker Model Runner, with endpoint discovery and guardrails in Akto.",
    docsUrl: ENDPOINTS_DISCOVERY_AGENTS_DOCS_URL,
    key: "DOCKER_MODEL_RUNNER_HOOK",
    component: <BannerComponent
        content="Discover and secure locally running models on Docker Model Runner, with endpoint discovery and guardrails in Akto."
        docsUrl={ENDPOINTS_DISCOVERY_AGENTS_DOCS_URL}
    />
}

const ollamaHookObj = {
    icon: '/public/ollama.svg',
    label: "Ollama",
    text: "Discover and secure locally running models on Ollama, with endpoint discovery and guardrails in Akto.",
    docsUrl: ENDPOINTS_DISCOVERY_AGENTS_DOCS_URL,
    key: "OLLAMA_HOOK",
    component: <BannerComponent
        content="Discover and secure locally running models on Ollama, with endpoint discovery and guardrails in Akto."
        docsUrl={ENDPOINTS_DISCOVERY_AGENTS_DOCS_URL}
    />
}

const DataDogConnector = lazy(() => import("./components/DataDogConnector"))

const dataDogConnectorObj = {
    icon: '/public/datadog-1.svg',
    label: "Datadog",
    text: "Import AI agent traces from Datadog LLM Observability.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/datadog',
    key: "DATADOG_TRACE_IMPORT",
    component: <Suspense fallback={null}><DataDogConnector /></Suspense>
}

// Datadog trace import records need a mini-runtime that knows source DATADOG; the flag keeps the connector hidden for accounts not yet on it
const datadogTraceImportEnabled = () => func.checkForFeatureSaas("DATADOG_TRACE_IMPORT")

const trueFoundryImportObj = {
    icon: '/public/trueFoundry.svg',
    label: "TrueFoundry",
    text: "Import your TrueFoundry proxy traffic, seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/truefoundry',
    key: "TRUEFOUNDRY",
    component: <BannerComponent
        content="Import your TrueFoundry proxy traffic, seamlessly in AKTO."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/truefoundry'
    />
}

const arcadeImportObj = {
    icon: '/public/arcade.svg',
    label: "Arcade",
    text: "Secure your Arcade AI agent tool calls with Akto guardrails.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/arcade',
    key: "ARCADE",
    component: <BannerComponent
        content="Secure your Arcade AI agent tool calls with Akto guardrails."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/arcade'
    />
}

const portkeyImportObj = {
    icon: '/public/portkey.png',
    label: "Portkey",
    text: "Import your Portkey gateway traffic, seamlessly into AKTO.",
    docsUrl: 'https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/portkey',
    key: "PORTKEY",
    component: <BannerComponent
        content="Import your Portkey gateway traffic, seamlessly in AKTO."
        docsUrl='https://ai-security-docs.akto.io/akto-argus-agentic-ai-security-for-homegrown-ai/connectors/ai-agent-security/portkey'
    />
}

const wizObj = {
    icon: '/public/wiz_logo.svg',
    label: 'Wiz',
    text: 'Once you connect Wiz, Akto will periodically import your API endpoints to keep your inventory up to date.',
    docsUrl: 'https://docs.akto.io/integrations/wiz',
    component: <WizSource/>,
    key: "WIZ"
}


const quick_start_policy_lines= [
    `{`,
    `    "Version": "2012-10-17",`,
    `    "Statement": [`,
    `        {`,
    `            "Sid": "1",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `                "autoscaling:DescribePolicies",`,
    `                "autoscaling:DescribeAutoScalingGroups",`,
    `                "autoscaling:DescribeScalingActivities",`,
    `                "autoscaling:DescribeLaunchConfigurations",`,
    `                "ec2:DescribeSubnets",`,
    `                "ec2:DescribeKeyPairs",`,
    `                "ec2:DescribeSecurityGroups"`,
    `            ],`,
    `            "Resource": "*"`,
    `        },`,
    `        {`,
    `            "Sid": "2",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `                "autoscaling:PutScalingPolicy",`,
    `                "autoscaling:UpdateAutoScalingGroup",`,
    `                "autoscaling:CreateAutoScalingGroup",`,
    `                "autoscaling:StartInstanceRefresh"`,
    `            ],`,
    `            "Resource": [`,
    `                "arn:aws:autoscaling:AWS_REGION:AWS_ACCOUNT_ID:autoScalingGroup:*:autoScalingGroupName/DASHBOARD_STACK_NAME*",`,
    `                "arn:aws:autoscaling:AWS_REGION:AWS_ACCOUNT_ID:autoScalingGroup:*:autoScalingGroupName/MIRRORING_STACK_NAME*"`,
    `            ]`,
    `        },`,
    `        {`,
    `            "Sid": "3",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `                "autoscaling:CreateLaunchConfiguration"`,
    `            ],`,
    `            "Resource": [`,
    `                "arn:aws:autoscaling:AWS_REGION:AWS_ACCOUNT_ID:launchConfiguration:*:launchConfigurationName/MIRRORING_STACK_NAME*",`,
    `                "arn:aws:autoscaling:AWS_REGION:AWS_ACCOUNT_ID:launchConfiguration:*:launchConfigurationName/DASHBOARD_STACK_NAME*"`,
    `             ]`,
    `        },`,
    `        {`,
    `            "Sid": "4",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `                "cloudformation:CreateStack",`,
    `                "cloudformation:DescribeStackResources",`,
    `                "cloudformation:DescribeStacks"`,
    `            ],`,
    `            "Resource": [`,
    `                "arn:aws:cloudformation:AWS_REGION:AWS_ACCOUNT_ID:stack/MIRRORING_STACK_NAME/*",`,
    `                "arn:aws:cloudformation:AWS_REGION:AWS_ACCOUNT_ID:stack/DASHBOARD_STACK_NAME/*"`,
    `            ]`,
    `        },`,
    `        {`,
    `            "Sid": "5",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `               "ec2:CreateTags"`,
    `            ],`,
    `            "Resource": [`,
    `                "*"`,
    `            ]`,
    `        },`,
    `        {`,
    `            "Sid": "6",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `                "ec2:CreateSecurityGroup",`,
    `                "ec2:CreateTags"`,
    `            ],`,
    `            "Resource": [`,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:security-group/*",`,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:security-group-rule/*",`,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:vpc/*"`,
    `            ]`,
    `        },`,
    `        {`,
    `            "Sid": "7", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "ec2:RevokeSecurityGroupEgress", `,
    `                "ec2:AuthorizeSecurityGroupEgress", `,
    `                "ec2:RevokeSecurityGroupIngress", `,
    `                "ec2:AuthorizeSecurityGroupIngress", `,
    `                "ec2:CreateTags"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:security-group/*", `,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:security-group-rule/*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "8", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "ec2:CreateTrafficMirrorTarget"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:traffic-mirror-target/*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "9", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "ec2:ModifyTrafficMirrorFilterNetworkServices", `,
    `                "ec2:CreateTrafficMirrorFilter"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:traffic-mirror-filter/*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "10", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "elasticloadbalancing:DescribeLoadBalancers", `,
    `                "elasticloadbalancing:DescribeListeners", `,
    `                "elasticloadbalancing:DescribeTargetGroups", `,
    `                "ec2:DescribeVpcs"`,
    `            ], `,
    `            "Resource": `,
    `                "*"`,
    `        }, `,
    `        {`,
    `            "Sid": "11", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "elasticloadbalancing:CreateListener", `,
    `                "elasticloadbalancing:ModifyLoadBalancerAttributes", `,
    `                "elasticloadbalancing:AddTags", `,
    `                "elasticloadbalancing:CreateLoadBalancer"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:elasticloadbalancing:AWS_REGION:AWS_ACCOUNT_ID:loadbalancer/net/*akto*/*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "12", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "elasticloadbalancing:AddTags", `,
    `                "elasticloadbalancing:CreateTargetGroup"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:elasticloadbalancing:AWS_REGION:AWS_ACCOUNT_ID:targetgroup/*akto*/*", `,
    `                "arn:aws:elasticloadbalancing:AWS_REGION:AWS_ACCOUNT_ID:targetgroup/*akto*/*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "13", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "lambda:GetFunction", `,
    `                "lambda:CreateFunction", `,
    `                "lambda:DeleteFunction", `,
    `                "lambda:UpdateFunctionConfiguration", `,
    `                "lambda:UpdateFunctionCode", `,
    `                "lambda:GetFunctionCodeSigningConfig", `,
    `                "lambda:InvokeFunction", `,
    `                "lambda:ListFunctions", `,
    `                "lambda:TagResource", `,
    `                "lambda:AddPermission"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:lambda:AWS_REGION:AWS_ACCOUNT_ID:function:*akto*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "14", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "lambda:ListFunctions" `,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:lambda:AWS_REGION:AWS_ACCOUNT_ID:function:*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "15", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "logs:CreateLogStream", `,
    `                "logs:PutRetentionPolicy", `,
    `                "logs:TagResource", `,
    `                "logs:CreateLogGroup"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:logs:AWS_REGION:AWS_ACCOUNT_ID:log-group:/aws/lambda/MIRRORING_STACK_NAME*", `,
    `                "arn:aws:logs:AWS_REGION:AWS_ACCOUNT_ID:log-group:/aws/lambda/MIRRORING_STACK_NAME*:log-stream:"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "16", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "iam:CreateRole", `,
    `                "iam:PutRolePolicy", `,
    `                "iam:GetRole", `,
    `                "iam:GetRolePolicy", `,
    `                "iam:TagRole", `,
    `                "iam:PassRole"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:iam::AWS_ACCOUNT_ID:role/service-role/*akto*", `,
    `                "arn:aws:iam::AWS_ACCOUNT_ID:role/*akto*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "17", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "iam:CreateInstanceProfile", `,
    `                "iam:GetInstanceProfile"`,
    `            ], `,
    `            "Resource": "arn:aws:iam::AWS_ACCOUNT_ID:instance-profile/MIRRORING_STACK_NAME*"`,
    `        }, `,
    `        {`,
    `            "Sid": "18", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "iam:AddRoleToInstanceProfile"`,
    `            ], `,
    `            "Resource": ["arn:aws:iam::AWS_ACCOUNT_ID:instance-profile/MIRRORING_STACK_NAME*", "arn:aws:iam::AWS_ACCOUNT_ID:role/MIRRORING_STACK_NAME-*"]`,
    `        }, `,
    `        {`,
    `            "Sid": "19", `,
    `            "Effect": "Allow", `,
    `            "Action": "s3:GetObject", `,
    `            "Resource": [`,
    `                "arn:aws:s3:::akto-setup-AWS_REGION/templates/get-akto-setup-details.zip", `,
    `                "arn:aws:s3:::akto-setup-AWS_REGION/templates/create-mirror-session.zip", `,
    `                "arn:aws:s3:::akto-setup-AWS_REGION/templates/configure_security_groups.zip", `,
    `                "arn:aws:s3:::akto-setup-AWS_REGION/templates/mirroring-collections-split.zip"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "20", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "events:DescribeRule", `,
    `                "events:PutRule", `,
    `                "events:PutTargets"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:events:AWS_REGION:AWS_ACCOUNT_ID:rule/MIRRORING_STACK_NAME-PeriodicRule"`,
    `            ]`,
    `        } `,
    `    ]`,
    `}`
]

const  quick_start_policy_lines_kubernetes = [
    `{`,
    `    "Version": "2012-10-17",`,
    `    "Statement": [`,
    `        {`,
    `            "Sid": "1",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `                "autoscaling:DescribePolicies",`,
    `                "autoscaling:DescribeAutoScalingGroups",`,
    `                "autoscaling:DescribeScalingActivities",`,
    `                "autoscaling:DescribeLaunchConfigurations",`,
    `                "ec2:DescribeSubnets",`,
    `                "ec2:DescribeKeyPairs",`,
    `                "cloudformation:DescribeStacks",`,
    `                "cloudformation:ListStacks",`,
    `                "ec2:DescribeSecurityGroups"`,
    `            ],`,
    `            "Resource": "*"`,
    `        },`,
    `        {`,
    `            "Sid": "2",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `                "autoscaling:PutScalingPolicy",`,
    `                "autoscaling:UpdateAutoScalingGroup",`,
    `                "autoscaling:CreateAutoScalingGroup",`,
    `                "autoscaling:StartInstanceRefresh"`,
    `            ],`,
    `            "Resource": [`,
    `                "arn:aws:autoscaling:AWS_REGION:AWS_ACCOUNT_ID:autoScalingGroup:*:autoScalingGroupName/*akto*",`,
    `                "arn:aws:autoscaling:AWS_REGION:AWS_ACCOUNT_ID:autoScalingGroup:*:autoScalingGroupName/*akto*"`,
    `            ]`,
    `        },`,
    `        {`,
    `            "Sid": "3",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `                "autoscaling:CreateLaunchConfiguration"`,
    `            ],`,
    `            "Resource": [`,
    `                "arn:aws:autoscaling:AWS_REGION:AWS_ACCOUNT_ID:launchConfiguration:*:launchConfigurationName/*akto*",`,
    `                "arn:aws:autoscaling:AWS_REGION:AWS_ACCOUNT_ID:launchConfiguration:*:launchConfigurationName/*akto*"`,
    `             ]`,
    `        },`,
    `        {`,
    `            "Sid": "4",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `                "cloudformation:CreateStack",`,
    `                "cloudformation:DescribeStackResources"`,
    `            ],`,
    `            "Resource": [`,
    `                "arn:aws:cloudformation:AWS_REGION:AWS_ACCOUNT_ID:stack/*akto*/*",`,
    `                "arn:aws:cloudformation:AWS_REGION:AWS_ACCOUNT_ID:stack/*akto*/*"`,
    `            ]`,
    `        },`,
    `        {`,
    `            "Sid": "5",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `               "ec2:CreateTags"`,
    `            ],`,
    `            "Resource": [`,
    `                "*"`,
    `            ]`,
    `        },`,
    `        {`,
    `            "Sid": "6",`,
    `            "Effect": "Allow",`,
    `            "Action": [`,
    `                "ec2:CreateSecurityGroup",`,
    `                "ec2:CreateTags"`,
    `            ],`,
    `            "Resource": [`,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:security-group/*",`,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:security-group-rule/*",`,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:vpc/*"`,
    `            ]`,
    `        },`,
    `        {`,
    `            "Sid": "7", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "ec2:RevokeSecurityGroupEgress", `,
    `                "ec2:AuthorizeSecurityGroupEgress", `,
    `                "ec2:RevokeSecurityGroupIngress", `,
    `                "ec2:AuthorizeSecurityGroupIngress", `,
    `                "ec2:CreateTags"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:security-group/*", `,
    `                "arn:aws:ec2:AWS_REGION:AWS_ACCOUNT_ID:security-group-rule/*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "10", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "elasticloadbalancing:DescribeLoadBalancers", `,
    `                "elasticloadbalancing:DescribeListeners", `,
    `                "elasticloadbalancing:DescribeTargetGroups", `,
    `                "ec2:DescribeVpcs"`,
    `            ], `,
    `            "Resource": `,
    `                "*"`,
    `        }, `,
    `        {`,
    `            "Sid": "11", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "elasticloadbalancing:CreateListener", `,
    `                "elasticloadbalancing:ModifyLoadBalancerAttributes", `,
    `                "elasticloadbalancing:AddTags", `,
    `                "elasticloadbalancing:CreateLoadBalancer"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:elasticloadbalancing:AWS_REGION:AWS_ACCOUNT_ID:loadbalancer/net/*akto*/*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "12", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "elasticloadbalancing:AddTags", `,
    `                "elasticloadbalancing:CreateTargetGroup"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:elasticloadbalancing:AWS_REGION:AWS_ACCOUNT_ID:targetgroup/*akto*/*", `,
    `                "arn:aws:elasticloadbalancing:AWS_REGION:AWS_ACCOUNT_ID:targetgroup/*akto*/*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "13", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "lambda:GetFunction", `,
    `                "lambda:CreateFunction", `,
    `                "lambda:DeleteFunction", `,
    `                "lambda:UpdateFunctionConfiguration", `,
    `                "lambda:UpdateFunctionCode", `,
    `                "lambda:GetFunctionCodeSigningConfig", `,
    `                "lambda:InvokeFunction", `,
    `                "lambda:ListFunctions", `,
    `                "lambda:TagResource", `,
    `                "lambda:AddPermission"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:lambda:AWS_REGION:AWS_ACCOUNT_ID:function:*akto*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "14", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "lambda:ListFunctions" `,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:lambda:AWS_REGION:AWS_ACCOUNT_ID:function:*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "15", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "logs:CreateLogStream", `,
    `                "logs:PutRetentionPolicy", `,
    `                "logs:TagResource", `,
    `                "logs:CreateLogGroup"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:logs:AWS_REGION:AWS_ACCOUNT_ID:log-group:/aws/lambda/*akto*", `,
    `                "arn:aws:logs:AWS_REGION:AWS_ACCOUNT_ID:log-group:/aws/lambda/*akto*:log-stream:"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "16", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "iam:CreateRole", `,
    `                "iam:PutRolePolicy", `,
    `                "iam:GetRole", `,
    `                "iam:GetRolePolicy", `,
    `                "iam:TagRole", `,
    `                "iam:PassRole"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:iam::AWS_ACCOUNT_ID:role/service-role/*akto*", `,
    `                "arn:aws:iam::AWS_ACCOUNT_ID:role/*akto*"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "17", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "iam:CreateInstanceProfile", `,
    `                "iam:GetInstanceProfile"`,
    `            ], `,
    `            "Resource": "arn:aws:iam::AWS_ACCOUNT_ID:instance-profile/*akto*"`,
    `        }, `,
    `        {`,
    `            "Sid": "18", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "iam:AddRoleToInstanceProfile"`,
    `            ], `,
    `            "Resource": ["arn:aws:iam::AWS_ACCOUNT_ID:instance-profile/*akto*", "arn:aws:iam::AWS_ACCOUNT_ID:role/*akto*"]`,
    `        }, `,
    `        {`,
    `            "Sid": "19", `,
    `            "Effect": "Allow", `,
    `            "Action": "s3:GetObject", `,
    `            "Resource": [`,
    `                "arn:aws:s3:::akto-setup-AWS_REGION/templates/get-akto-setup-details.zip", `,
    `                "arn:aws:s3:::akto-setup-AWS_REGION/templates/create-mirror-session.zip", `,
    `                "arn:aws:s3:::akto-setup-AWS_REGION/templates/configure_security_groups.zip", `,
    `                "arn:aws:s3:::akto-setup-AWS_REGION/templates/mirroring-collections-split.zip"`,
    `            ]`,
    `        }, `,
    `        {`,
    `            "Sid": "20", `,
    `            "Effect": "Allow", `,
    `            "Action": [`,
    `                "events:DescribeRule", `,
    `                "events:PutRule", `,
    `                "events:PutTargets"`,
    `            ], `,
    `            "Resource": [`,
    `                "arn:aws:events:AWS_REGION:AWS_ACCOUNT_ID:rule/*akto*"`,
    `            ]`,
    `        } `,
    `    ]`,
    `}`
]

const yaml_fargate =[
    `"AKTO_NLB": "<AKTO_NLB_IP>",`,
    `"AKTO_MONGO_IP": "<AKTO_MONGO_CONN>"`   
]

const yaml_kubernetes = [
    `apiVersion: apps/v1`,
    `kind: DaemonSet`,
    `metadata:`,
    `  name: akto-k8s`,
    `  namespace: {NAMESPACE}`,
    `  labels:`,
    `    app: {APP_NAME}`,
    `spec:`,
    `  selector:`,
    `    matchLabels:`,
    `      app: {APP_NAME}`,
    `  template:`,
    `    metadata:`,
    `      labels:`,
    `        app: {APP_NAME}`,
    `    spec:`,
    `      hostNetwork: true`,
    `      containers:`,
    `      - name: mirror-api-logging`,
    `        image: aktosecurity/mirror-api-logging:k8s_agent`,
    `        env: `,
    `          - name: AKTO_TRAFFIC_BATCH_TIME_SECS`,
    `            value: "10"`,
    `          - name: AKTO_TRAFFIC_BATCH_SIZE`,
    `            value: "100"`,
    `          - name: AKTO_INFRA_MIRRORING_MODE`,
    `            value: "gcp"`,
    `          - name: AKTO_KAFKA_BROKER_MAL`,
    `            value: "<AKTO_NLB_IP>:9092"`,
    `          - name: AKTO_MONGO_CONN`,
    `            value: "<AKTO_MONGO_CONN>"`,
]



// Helper function to resolve documentation URLs based on dashboard category
// Supports two formats:
// 1. String: 'https://docs.akto.io/...' - returns as-is (single URL for all dashboards)
// 2. Object: { api: '...', agentic: '...' } - resolves based on category (multiple URLs)
const getDocsUrl = (connector, dashboardCategory) => {
    if (!connector.docsUrl) {
        return null;  // Gracefully handle missing docsUrl
    }

    // If it's already a string, return it (backward compatible - single URL)
    if (typeof connector.docsUrl === 'string') {
        return connector.docsUrl;
    }

    // If it's an object, resolve based on category
    if (typeof connector.docsUrl === 'object' && !Array.isArray(connector.docsUrl)) {
        const urlMap = connector.docsUrl;

        // Check category-specific URLs
        if (isAgenticSecurityCategory(dashboardCategory) && urlMap.agentic) {
            return urlMap.agentic;
        }
        if (isEndpointSecurityCategory(dashboardCategory) && urlMap.endpoint) {
            return urlMap.endpoint;
        }
        if (isDastCategory(dashboardCategory) && urlMap.dast) {
            return urlMap.dast;
        }
        if (isApiSecurityCategory(dashboardCategory) && urlMap.api) {
            return urlMap.api;
        }

        // If no category match found, return the first available URL as fallback
        const availableUrls = Object.values(urlMap).filter(url => url);
        if (availableUrls.length > 0) {
            return availableUrls[0];
        }

        return null;
    }

    // If it's a function, call it with the category
    if (typeof connector.docsUrl === 'function') {
        try {
            return connector.docsUrl(dashboardCategory);
        } catch (error) {
            return null;
        }
    }

    return null;
};

const quickStartFunc = {

    getConnectorsListCategorized: function () {
        // Virtual Machines
        const vm = [
            dockerObj, tcpObj, mitmProxyObj
        ];
        
        // Source code
        const sourceCode = [
            apiInventoryFromSourceCodeObj, githubObj, gitlabObj, bitbucketObj
        ];

        // Hybrid Saas
        const hybridSaas = [
            hybridSaasObj, authenticationTokenObj
        ];

        // Kubernetes
        const kubernetes = [
            kubernetesObj, openshiftObj, ebpfObj, ebpfMTLSObj
        ];

        // API Gateways
        const apiGateways = [
            apigeeObj, iisObj, azureObj, cloudflareObj, f5Obj, kongmeshObj, layer7Obj, threescaleObj, nginxObj, haproxyObj, envoyObj, istioObj, kongObj, ibmapiconnectObj, citrixObj, azureappserviceObj, mulesoftObj
        ];

        // Mirroring
        const mirroring = [
            mirroringObj, gcpObj
        ];

        // AWS Services
        const awsServices = [
            awsApiGatewayObj, awsLambdaObj, eksObj, fargateObj, beanStalkObj, ecsObj
        ];

        // GCP Services
        const gcpServices = [
            gcpObj, apigeeObj, gcrObj, gcrfuncObj, gkeObj
        ];

        // Azure Services
        const azureServices = [
            azureappserviceObj, aksObj, azureopenshiftObj, azurefuncObj, azurecontainerappObj, azureObj
        ];

        // Manual
        const manual = [
            burpObj, postmanObj, harFileUploadObj, openApiObj, wsdlApiObj, graphqlApiIObj
        ];

        // Crawler
        const crawler = [
            aktoJaxObj
        ];

        const aiScanConnectors = [
            geminiObj, openAIObj, claudeObj, deepseekObj, llamaObj, grokObj, customAIObj, huggingFaceObj
        ]

        const agenticProxies = [
            aiAgentGlobalProxy, aiAgentGateway
        ]

        const apiConnectors = [
            asyncGuardrailObj, inlineGuardrailObj
        ]

        const aiAgentConnectors = [
            awsBedrockObj, awsAgentCoreObj, alibabaCloudObj, azureFoundryImportObj, gcpVertexAiImportObj, databricksImportObj, googleVertexAIObj, ibmWatsonxObj, customAgentObj,
            n8nImportObj, langchainImportObj, snowflakeObj, newRelicImportObj, ...(datadogTraceImportEnabled() ? [dataDogConnectorObj] : []),
            vertexAICustomDeployedModelImportObj, salesforceImportObj
        ]

        const aiMcpGatewayConnectors = [
            litellmImportObj, difyImportObj, trueFoundryImportObj, arcadeImportObj, portkeyImportObj
        ]

        // MCP Scan
        const mcpScan = [
            mcpReconObj, mcpScanObj
        ];

        // Akto SDK
        const aktoSdk = [
            goObj, javaObj, nodejsObj, pythonObj
        ];

        // Secure Web Networks
        const secureWebNetworks = [
            cloudflareWarpObj, /* zscalerObj */
        ];

        const browserExtensions = [
            chromeExtensionObj, firefoxExtensionObj, safariExtensionObj
        ]

        // Endpoint Agents
        // CLI-only agents. IDE/editor integrations live in agenticIdes below.
        const agenticClis = [
            claudeCodeCliHookObj, geminiCliHookObj, githubCopilotHookObj, codexHookObj, hermesHookObj,
            kiroCliObj, claudeInferenceHookObj, grokBotInferenceHookObj, ampHookObj, antigravityCliObj,
        ]

        const agenticIdes = [
            cursorHookObj, vsCodeObj, chatgptIdeObj, githubCopilotIdeObj, visualStudioObj,
            claudeDesktopObj, claudeCoworkObj, openCodeHookObj, neovimHookObj,
            kiroObj, intellijHookObj, antigravityObj,
        ]

        const localHostedModels = [
            sglangHookObj, vllmHookObj, dockerModelRunnerHookObj, ollamaHookObj,
        ]

        const endpointManagement = [
            microsoftDefenderObj, microsoftDefenderRunQueriesObj, sentinelOneObj, crowdStrikeObj
        ]

        const mdmTools = [
            intuneEndpointObj, ninjaoneEndpointObj, automoxEndpointObj,
            jamfEndpointObj, kandjiEndpointObj, customEndpointObj
        ]

        const thirdPartySoftware = [
            wizObj, impervaImportObj
        ]

       if(func.checkLocal() || func.isLimitedAccount()){
           return {
               "Manual": manual
           }
       }

        let connectors = {}

        if(isAgenticSecurityCategory()){
            connectors = {
                "Agentic Proxies": [...agenticProxies, sidecarEgressProxy],
                "APIs": apiConnectors,
                "AI Agent Platforms": aiAgentConnectors,
                "AI/MCP Gateway": aiMcpGatewayConnectors,
                "AI Model Security": aiScanConnectors,
                "MCP": mcpScan,
                "Kubernetes": kubernetes,
                "API Gateways": apiGateways,
                // SaaS only, behind the ATLAS_S3_LOG_EXPORT feature flag.
                ...((!func.checkOnPrem() && func.checkForFeatureSaas("ATLAS_S3_LOG_EXPORT")) ? { "Log Export": [argusS3ExportObj] } : {}),
            }
        } else if (isDastCategory()) {
            connectors["DAST"] = crawler
        } else if(isEndpointSecurityCategory()){
            // Atlas (Akto Atlas - Endpoint Security) - DEMO ONLY

            // Add mcpWrapperObj to a hidden array for connector lookup only
            const hiddenConnectors = [mcpWrapperObj];

            // Vendor groups intentionally repeat connectors that also appear under
            // Agentic CLIs / IDEs & Apps, so each vendor page is complete on its own.
            const anthropicConnectors = [
                anthropicImportObj, claudeDesktopObj, claudeCoworkObj, claudeCodeCliHookObj, claudeInferenceHookObj,
            ]

            const openaiConnectors = [
                openaiImportObj, chatgptIdeObj, codexHookObj,
            ]

            const personalAiAgents = [
                openaiDotsObj, grokBotObj, metaMuseObj, instinctObj,
            ]

            const microsoftConnectors = [
                m365CopilotObj, copilotStudioImportObj, copilotStudioMultiEnvImportObj,
            ]

            connectors = {
                "Agentic CLIs": agenticClis,
                "Agentic IDEs & Apps": agenticIdes,
                "Endpoint Management": endpointManagement,
                "MDM Tools": mdmTools,
                "Agentic Proxies": [...agenticProxies, litellmAtlasObj],
                "Personal AI Agents": personalAiAgents,
                "Claude Suite": anthropicConnectors,
                "ChatGPT Suite": openaiConnectors,
                "Microsoft Suite": microsoftConnectors,
                "Platform connectors": [amazonQuickObj, gleanObj],
                "Browser Extension": browserExtensions,
                "Locally Hosted Models": localHostedModels,
                "Secure Web Networks": secureWebNetworks,
                // SaaS only, behind the ATLAS_S3_LOG_EXPORT feature flag.
                ...((!func.checkOnPrem() && func.checkForFeatureSaas("ATLAS_S3_LOG_EXPORT")) ? { "Log Export": [atlasS3ExportObj] } : {}),
                "": hiddenConnectors, // Hidden category for connector lookup
            };
        } else {
            // API Security - all categories
            connectors = {
                "Hybrid SaaS": hybridSaas,
                ...connectors,
                "Kubernetes": kubernetes,
                "API Gateways": apiGateways,
                "Mirroring": mirroring,
                "AWS Services": awsServices,
                "GCP Services": gcpServices,
                "Azure Services": azureServices,
                "Manual": manual,
                "Akto SDK": aktoSdk,
                "Virtual Machines": vm,
                "Third Party Software": thirdPartySoftware,
                // "Source Code": sourceCode,
            }
        }

        return connectors;
    },
    getSourceCodeConnectors: function () {
        const sourceCode = [
            apiInventoryFromSourceCodeObj, githubObj, gitlabObj, bitbucketObj
        ];
        return sourceCode
    },

    getConnectorsList: function () {
        const argusConnectors = isAgenticSecurityCategory() ? [newRelicImportObj, ...(datadogTraceImportEnabled() ? [dataDogConnectorObj] : [])] : []

        if(func.checkLocal() || func.isLimitedAccount()){
            return [burpObj, postmanObj, openApiObj, harFileUploadObj, impervaImportObj, n8nImportObj, langchainImportObj, copilotStudioImportObj, copilotStudioMultiEnvImportObj, litellmImportObj, difyImportObj, claudeCodeCliHookObj, geminiCliHookObj, githubCopilotHookObj, codexHookObj, intellijHookObj, antigravityObj, databricksImportObj, azureFoundryImportObj, gcpVertexAiImportObj, neovimHookObj, openCodeHookObj, hermesHookObj, ...argusConnectors]
        }

        // Combine all categories into connectorsList
        let connectorsList = [
            gcpObj, kubernetesObj, fargateObj, nginxObj, burpObj, postmanObj,
            openApiObj, beanStalkObj, eksObj, dockerObj, envoyObj, mcpScanObj, mcpProxyObj, mcpGateway, mcpWrapperObj, impervaImportObj, n8nImportObj, langchainImportObj, copilotStudioImportObj, copilotStudioMultiEnvImportObj, litellmImportObj, difyImportObj, claudeCodeCliHookObj, geminiCliHookObj, githubCopilotHookObj, codexHookObj, intellijHookObj, antigravityObj, databricksImportObj, azureFoundryImportObj, gcpVertexAiImportObj, trueFoundryImportObj, arcadeImportObj, portkeyImportObj, vertexAICustomDeployedModelImportObj, neovimHookObj, openCodeHookObj,hermesHookObj,
            harFileUploadObj, kongObj, tcpObj, mirroringObj, hybridSaasObj, authenticationTokenObj, apiInventoryFromSourceCodeObj,
            ebpfObj, ebpfMTLSObj, istioObj, pythonObj, awsApiGatewayObj, awsLambdaObj,
            apigeeObj, iisObj, azureObj, cloudflareObj, f5Obj, goObj, haproxyObj, javaObj, kongmeshObj, layer7Obj, nodejsObj, openshiftObj, threescaleObj, githubObj, gitlabObj, bitbucketObj, aktoJaxObj,
            cloudflareWarpObj, /* zscalerObj, */ snowflakeObj, ...argusConnectors,
            intuneEndpointObj, ninjaoneEndpointObj, automoxEndpointObj,
            jamfEndpointObj, kandjiEndpointObj, customEndpointObj,
            microsoftDefenderObj, microsoftDefenderRunQueriesObj, sentinelOneObj, crowdStrikeObj
        ]

        if(isGenAISecurityCategory() || isAgenticSecurityCategory()){
            connectorsList = connectorsList.concat([
                geminiObj, openAIObj, claudeObj, deepseekObj, llamaObj, grokObj, customAIObj, huggingFaceObj,
                awsBedrockObj, alibabaCloudObj, azureFoundryImportObj, gcpVertexAiImportObj, databricksImportObj, vertexAICustomDeployedModelImportObj, googleVertexAIObj, ibmWatsonxObj, customAgentObj, agenticShieldObj,
                n8nImportObj, langchainImportObj, copilotStudioImportObj, litellmImportObj, difyImportObj, claudeCodeCliHookObj, geminiCliHookObj, githubCopilotHookObj, codexHookObj, intellijHookObj, antigravityObj, trueFoundryImportObj, arcadeImportObj, portkeyImportObj, salesforceImportObj, anthropicImportObj, openaiImportObj, kubernetesObj, openshiftObj, ebpfObj, ebpfMTLSObj, neovimHookObj, openCodeHookObj,hermesHookObj,
                apigeeObj, iisObj, azureObj, cloudflareObj, f5Obj, kongmeshObj, layer7Obj, threescaleObj, nginxObj, haproxyObj, envoyObj, istioObj, kongObj, ibmapiconnectObj, citrixObj, azureappserviceObj, mulesoftObj,
                intuneEndpointObj, ninjaoneEndpointObj, automoxEndpointObj,
                jamfEndpointObj, kandjiEndpointObj, customEndpointObj,
                microsoftDefenderObj, microsoftDefenderRunQueriesObj, sentinelOneObj, crowdStrikeObj
            ])
        }

        return connectorsList
    },

    convertListForMenu: function(items) {
        const arr = items.map((item,index)=> {
            let label = (
                <div style={{display: 'flex', gap: '4px', alignItems: 'center'}}>
                    <Avatar customer size="extraSmall" name={item.label} source={item.icon}/>
                    {item.label}
                    {item.badge  ? <Badge size='small' status='success'>{item.badge}</Badge> : null}
                </div>
            )
            return{
                id: index + 1,
                label: label,
                value: item.label,
            }
        })

        return arr
    },

    getDocsUrl: getDocsUrl,

    getPolicyLines: function(key){
        switch(key) {
            case "AWS":
                return quick_start_policy_lines

            case "FARGATE":
                return quick_start_policy_lines_kubernetes

            case "KUBERNETES":
                return quick_start_policy_lines_kubernetes

            default:
                return []
        }
    },

    getYamlLines: function(key){
        switch(key){
            case "FARGATE":
                return yaml_fargate

            case "KUBERNETES":
                return yaml_kubernetes

            default :
                return []
        }
    },

    convertLbList: function(lbList){
        const arr = lbList.map((item) => {
            return{
                label: item.resourceName,
                value: item.resourceId,
            }
        })
        return arr
    },

    getValuesArr: function(lbList){
        let arr = []
        lbList.forEach((element) => {
            arr.push(element.resourceId)
        })
        return arr
    },

    getLBListFromValues: function(valuesArr,mapNameToId){
        const arr = valuesArr.map((element) => {
            return{
                resourceId: element,
                resourceName: mapNameToId[element]
            }
        })
        return arr
    },

    getDesiredSteps: function(url) {
        const steps = [
            {
              textComponent: <span>Grab the policy JSON below and navigate to Akto Dashboard's current role by clicking <a target='_blank' href={url}>here</a>.</span>, 
            },
            {
              text: "We will create an inline policy, navigate to JSON tab and paste the copied JSON here."
            },
            {
              text: "Click on 'Review policy'."
            },
            {
              text: "Now lets name the policy as 'AktoDashboardPolicy'."
            },
            {
              text: "Finally create the policy by clicking on 'Create policy'."
            },
        ]
        return steps
    },

    renderProgressBar: function (creationTimeInMs, progressBar){
        const progressBarCopy = JSON.parse(JSON.stringify(progressBar))
        progressBarCopy.show = true;
        const currTimeInMs = Date.now();
        const maxDeploymentTimeInMs = progressBarCopy.max_deployment_time_in_ms;
        let progressPercent = ((currTimeInMs - creationTimeInMs) * 100) / maxDeploymentTimeInMs
        if (progressPercent > 90) {
            progressPercent = 90;
        }
        // to add more else if blocks to handle cases where deployment is stuck
        progressBarCopy.value = Math.round(progressPercent);
        return progressBarCopy
      },
  
      removeProgressBarAndStatuschecks: function(progressBar) {
        const progressBarCopy = JSON.parse(JSON.stringify(progressBar))
        progressBarCopy.show = false;
        progressBarCopy.value = 0;
        return progressBarCopy
      }
}

export default quickStartFunc
