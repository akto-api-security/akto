import React, { useEffect, useState } from 'react'
import { useNavigate } from 'react-router-dom';
import { Link } from '@shopify/polaris';
import settingFunctions from '../../module';
import settingRequests from '../../api';
import CustomSamlSso from './CustomSamlSso';
import CopyCommand from '../../../../components/shared/CopyCommand';
import SsoGroupRoleMapping from './SsoGroupRoleMapping';

function OneLoginSso() {

    const navigate = useNavigate()
    const hostname = window.location.origin;
    const entityId = hostname;
    const AcsUrl = hostname + "/signup-onelogin-saml";
    const acsUrlValidator = "^" + AcsUrl.replace(/[.*+?^${}()|[\]\\/]/g, '\\$&') + "$";
    const [loading, setLoading] = useState(false)

    const [loginUrl, setLoginUrl] = useState('')
    const [oneLoginIssuer, setOneLoginIssuer] = useState('')
    const [groupRoleMapping, setGroupRoleMapping] = useState({})
    const [removeAccessWithoutGroup, setRemoveAccessWithoutGroup] = useState(false)

    const cardContent = (
        <>
            Enable Login via OneLogin on your Akto dashboard using SAML. Prefer OpenID Connect?{' '}
            <Link onClick={() => navigate('/dashboard/settings/integrations/onelogin_oidc_sso')}>Set up OneLogin with OpenID Connect</Link>
        </>
    )

    const orgName = window.USER_NAME?.split('@')?.[1]

    const integrationSteps = [
        {
            text: "In the OneLogin admin portal, go to 'Applications' > 'Applications' and click 'Add App'. Search for 'SAML Custom Connector (Advanced)', name it 'Akto' and save.",
        },
        {
            text: "Open the 'Configuration' tab. In 'Audience (EntityID)', fill the below text.",
            component: <CopyCommand command={entityId} />
        },
        {
            text: "In 'Recipient' and 'ACS (Consumer) URL', fill the below text.",
            component: <CopyCommand command={AcsUrl} />
        },
        {
            text: "In 'ACS (Consumer) URL Validator', fill the below text.",
            component: <CopyCommand command={acsUrlValidator} />
        },
        {
            text: "In 'RelayState', fill the below text. Set 'SAML nameID format' to 'Email', set 'SAML signature element' to 'Assertion' and save.",
            component: <CopyCommand command={orgName} />
        },
        {
            text: "Open the 'Parameters' tab. Add a parameter named 'email' with value 'Email' and tick 'Include in SAML assertion'.",
        },
        {
            text: "To map OneLogin groups to Akto roles, add a parameter named 'groups', tick 'Include in SAML assertion' and 'Multi-value parameter', and set its value to the attribute that holds group membership, such as 'MemberOf' or 'User Roles'.",
        },
        {
            text: "Give users access from the 'Access' or 'Users' tab. Then click 'More Actions' > 'SAML Metadata' to download the metadata XML file.",
        }
    ]

    const handleSubmit = async(files) => {
        const infoObj = settingFunctions.getParsedXml(files.content)
        setLoading(true)
        await settingRequests.addAzureSso(infoObj.loginUrl, infoObj.certificate, infoObj.entityId, entityId, AcsUrl, "ONELOGIN");
        fetchData();
    }

    const fetchData = async () => {
        try {
            setLoading(true)
            await settingRequests.fetchAzureSso("ONELOGIN").then((resp)=> {
                setLoginUrl(resp.loginUrl)
                setOneLoginIssuer(resp.ssoEntityId)
                setGroupRoleMapping(resp.groupRoleMapping || {})
                setRemoveAccessWithoutGroup(resp.removeAccessWithoutGroup === true)
            })
            setLoading(false)
        } catch (error) {
            setLoading(false)
        }
    }

    useEffect(() => {
        fetchData()
    },[])

    const handleDelete = async() => {
        await settingRequests.deleteAzureSso("ONELOGIN")
    }

    return (
        <CustomSamlSso
            ssoType={"OneLogin"}
            entityTitle="OneLogin Issuer URL"
            entityId={oneLoginIssuer}
            loginURL={loginUrl}
            signinUrl={AcsUrl}
            integrationSteps={integrationSteps}
            cardContent={cardContent}
            handleSubmitOutSide={handleSubmit}
            handleDeleteOutside={handleDelete}
            samlUrlDocs={'onelogin-saml'}
            pageTitle={"OneLogin SSO SAML"}
            titleBadge="Beta"
            loading={loading}
            certificateName={"SAML Metadata XML"}
            additionalComponent={<SsoGroupRoleMapping configType={"ONELOGIN"} savedMapping={groupRoleMapping} savedRemoveAccessWithoutGroup={removeAccessWithoutGroup} />}
        />
    )
}

export default OneLoginSso
