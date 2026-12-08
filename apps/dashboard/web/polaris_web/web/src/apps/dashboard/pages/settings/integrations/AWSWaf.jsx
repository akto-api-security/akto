import { LegacyCard, Text, TextField, VerticalStack } from '@shopify/polaris';
import React, { useState, useEffect } from 'react'
import PasswordTextField from '../../../components/layouts/PasswordTextField';
import IntegrationsLayout from './IntegrationsLayout';
import settingRequests from '../api';
import func from '@/util/func'
import { usePermissions, whenAllowed } from '@/util/permissions'
import ThreatPoliciesDropdown from '../../../components/shared/ThreatPoliciesDropdown';

function AWSWaf() {
    const { canCall } = usePermissions()
    const [accessKey, setAccessKey] = useState('');
    const [secretKey, setSecretKey] = useState('');
    const [region, setRegion] = useState('');
    const [ruleSetId, setRuleSetId] = useState('');
    const [ruleSetName, setRuleSetName] = useState('');
    const [isPresent, setIsPresent] = useState(false);
    const [severityLevels, setSeverityLevels] = useState([]);
    const [threatPolicies, setThreatPolicies] = useState([]);
    const wafCard = (
        <LegacyCard
            primaryFooterAction={{content: 'Save', onAction: () => addAwsWafIntegration(), ...whenAllowed(canCall('api/addAwsWafIntegration'))}}
            secondaryFooterActions={[{content: 'Delete', onAction: () => deleteAwsWafIntegration(), ...whenAllowed(canCall('api/deleteCloudflareWafIntegration')), ...(isPresent ? {} : {disabled: true})}]}
        >
          <LegacyCard.Section>
            <Text variant="headingMd">Integrate AWS-WAF</Text>
          </LegacyCard.Section>

          <LegacyCard.Section>
            <VerticalStack gap={"2"}>
                <TextField value={accessKey} onChange={setAccessKey} label="AWS access key ID" placeholder="Access key ID" disabled={isPresent}/>
                <PasswordTextField text={secretKey}
                                    setField={setSecretKey} onFunc={true} field={secretKey}
                                    disabled={isPresent}
                                    helpText={isPresent ? "Credentials are saved. To change them, delete the integration and add it again." : ""}
                                    label="AWS secret access key"
                />
                <TextField value={region} onChange={setRegion} label="AWS region" placeholder="us-east-1" helpText="Region of your Web ACL."/>
                {ruleSetId ?
                  <Text variant="bodyMd" color="subdued">{`Blocked IPs go to IP set ${ruleSetName}. Add it as a Block rule in your Web ACL.`}</Text> :
                  <Text variant="bodyMd" color="subdued">
                    On save, Akto uses the IP set akto-blocked-ips in this region and creates it if it doesn't exist.
                  </Text>
                }
                <ThreatPoliciesDropdown
                  threatPolicies={threatPolicies}
                  setThreatPolicies={setThreatPolicies}
                />
            </VerticalStack>
          </LegacyCard.Section>
        </LegacyCard>
    )

    async function addAwsWafIntegration(){
      await settingRequests.addAwsWafIntegration(accessKey, secretKey, region, severityLevels, threatPolicies)
      setSecretKey('')
      window.IS_AWS_WAF_INTEGRATED = 'true'
      func.setToast(true, false, "Successfully added Aws Waf Integration")
      fetchIntegration()
    }

    async function deleteAwsWafIntegration() {
      await settingRequests.deleteCloudflareWafIntegration('AWS_WAF')
      window.IS_AWS_WAF_INTEGRATED = 'false'
      func.setToast(true, false, "Successfully deleted Aws Waf Integration")
      fetchIntegration()
    }

    async function fetchIntegration() {
      const resp = await settingRequests.fetchAwsWafIntegration()
      const config = resp?.wafConfig
      setIsPresent(Boolean(config))
      setAccessKey(config?.awsAccessKey || '')
      setSecretKey('')
      setRegion(config?.region || '')
      setRuleSetId(config?.ruleSetId || '')
      setRuleSetName(config?.ruleSetName || '')
      setSeverityLevels(config?.severityLevels || [])
      setThreatPolicies(config?.threatPolicies || [])
    }

    useEffect(() => {
      fetchIntegration()
      // fetch call
      // bool set
    }, [])

    let cardContent = "Seamlessly enhance your web application security with AWS-WAF integration, empowering you to efficiently detect vulnerabilities, analyze and intercept web traffic, and fortify your digital defenses. "
    return (
        <IntegrationsLayout title= "AWS WAF" cardContent={cardContent} component={wafCard} docsUrl="" readOnly={!canCall('api/addAwsWafIntegration')}/> 
    )
}

export default AWSWaf;