import React, { useEffect, useState } from 'react'
import { useNavigate } from 'react-router-dom';
import { Badge, Button, Form, FormLayout, HorizontalStack, LegacyCard, Link, Text, TextField, VerticalStack } from '@shopify/polaris';
import settingRequests from '../../api';
import func from "@/util/func"
import { usePermissions } from "@/util/permissions"
import CopyCommand from '../../../../components/shared/CopyCommand';
import AllowedAction from '../../../../components/shared/AllowedAction';
import SpinnerCentered from '../../../../components/progress/SpinnerCentered';
import IntegrationsLayout from '../IntegrationsLayout';
import StepsComponent from '../components/StepsComponent';
import Details from '../components/Details';
import DeleteModal from '../components/DeleteModal';
import SsoGroupRoleMapping from './SsoGroupRoleMapping';

function OneLoginOidcSso() {
    const { canCall } = usePermissions()
    const navigate = useNavigate()
    const redirectUri = window.location.origin + "/signup-onelogin-oidc"

    const [componentType, setComponentType] = useState(0)
    const [loading, setLoading] = useState(false)
    const [showDeleteModal, setShowDeleteModal] = useState(false)
    const [issuerUrl, setIssuerUrl] = useState('')
    const [clientId, setClientId] = useState('')
    const [clientSecret, setClientSecret] = useState('')
    const [groupRoleMapping, setGroupRoleMapping] = useState({})
    const [removeAccessWithoutGroup, setRemoveAccessWithoutGroup] = useState(false)

    const integrationSteps = [
        {
            text: "In the OneLogin admin portal, go to 'Applications' > 'Applications' and click 'Add App'. Search for 'OpenId Connect', select 'OpenId Connect (OIDC)', name it 'Akto' and save.",
        },
        {
            text: "Open the 'Configuration' tab. In 'Redirect URI's', add the below URL and save.",
            component: <CopyCommand command={redirectUri} />
        },
        {
            text: "In 'Login Url' on the same tab, add the below URL and save. The Akto tile in the OneLogin portal opens it.",
            component: <CopyCommand command={window.location.origin + "/sso-login"} />
        },
        {
            text: "To map OneLogin groups to Akto roles, open the 'Parameters' tab and click 'Groups'. Set 'Default if no value' to 'User Roles', pick 'Semicolon Delimited input (Multi-value output)' and save.",
        },
        {
            text: "Give users access from the 'Access' or 'Users' tab.",
        },
        {
            text: "Open the 'SSO' tab and copy the Client ID and Client Secret. Your issuer URL is https://<your-subdomain>.onelogin.com/oidc/2.",
        }
    ]

    const fetchData = async () => {
        setLoading(true)
        try {
            const resp = await settingRequests.fetchOneLoginOidcSso()
            if (resp?.clientId) {
                setIssuerUrl(resp.issuerUrl)
                setClientId(resp.clientId)
                setGroupRoleMapping(resp.groupRoleMapping || {})
                setRemoveAccessWithoutGroup(resp.removeAccessWithoutGroup === true)
                setComponentType(2)
            }
        } catch (e) {
            // Error toast already shown by the request interceptor
        } finally {
            setLoading(false)
        }
    }

    useEffect(() => {
        fetchData()
    }, [])

    const handleSubmit = async () => {
        setLoading(true)
        try {
            await settingRequests.addOneLoginOidcSso(issuerUrl.trim(), clientId.trim(), clientSecret.trim(), redirectUri)
            setClientSecret('')
            func.setToast(true, false, "OneLogin SSO added successfully.")
            await fetchData()
        } catch (e) {
            // Error toast already shown by the request interceptor
            setLoading(false)
        }
    }

    const handleDelete = async () => {
        await settingRequests.deleteOneLoginOidcSso()
        func.setToast(true, false, "SSO credentials deleted successfully.")
        setShowDeleteModal(false)
        setIssuerUrl('')
        setClientId('')
        setComponentType(0)
    }

    const formComponent = (
        <LegacyCard.Section>
            <Form onSubmit={handleSubmit}>
                <FormLayout>
                    <TextField label="Issuer URL" value={issuerUrl} onChange={setIssuerUrl}
                        placeholder="https://your-subdomain.onelogin.com/oidc/2" autoComplete="off" />
                    <TextField label="Client ID" value={clientId} onChange={setClientId} autoComplete="off" />
                    <TextField label="Client Secret" value={clientSecret} onChange={setClientSecret} type="password" autoComplete="off" />
                    <HorizontalStack align="end">
                        <AllowedAction allowed={canCall('api/addOneLoginOidcSso')}>
                            <Button submit primary disabled={!issuerUrl.trim() || !clientId.trim() || !clientSecret.trim()}>Submit</Button>
                        </AllowedAction>
                    </HorizontalStack>
                </FormLayout>
            </Form>
        </LegacyCard.Section>
    )

    const detailValues = [
        { title: 'Issuer URL', value: issuerUrl },
        { title: 'Client ID', value: clientId },
        { title: 'Redirect URI', value: redirectUri },
    ]

    const component = loading ? <SpinnerCentered /> : (
        <VerticalStack gap="4">
            <LegacyCard title="OneLogin SSO OpenID Connect">
                {componentType === 0 ? <StepsComponent integrationSteps={integrationSteps} onClickFunc={() => setComponentType(1)} />
                    : componentType === 1 ? formComponent
                    : <Details values={detailValues} onClickFunc={() => setShowDeleteModal(true)} deleteAllowed={canCall('api/deleteOneLoginOidcSso')} />}
            </LegacyCard>
            {componentType === 2 &&
                <SsoGroupRoleMapping savedMapping={groupRoleMapping} savedRemoveAccessWithoutGroup={removeAccessWithoutGroup}
                    saveMapping={settingRequests.saveOneLoginOidcGroupRoleMapping} saveApi="api/saveOneLoginOidcGroupRoleMapping" />}
        </VerticalStack>
    )

    const cardContent = (
        <VerticalStack gap="2">
            <Text>Enable Login via OneLogin on your Akto dashboard using OpenID Connect.</Text>
            <HorizontalStack gap="1">
                <Text>Prefer SAML?</Text>
                <Link onClick={() => navigate('/dashboard/settings/integrations/onelogin_sso')}>Set up OneLogin with SAML</Link>
            </HorizontalStack>
        </VerticalStack>
    )

    return (
        <>
            <IntegrationsLayout title={<HorizontalStack gap="2" blockAlign="center"><span>OneLogin SSO OpenID Connect</span><Badge status="info">Beta</Badge></HorizontalStack>} cardContent={cardContent} component={component} readOnly={!canCall('api/addOneLoginOidcSso')} />
            <DeleteModal showDeleteModal={showDeleteModal} setShowDeleteModal={setShowDeleteModal} SsoType="OneLogin" onAction={handleDelete} allowed={canCall('api/deleteOneLoginOidcSso')} />
        </>
    )
}

export default OneLoginOidcSso
