import React from 'react'
import Auth0Redirects from '../components/Auth0Redirects'

function PageDomainNotAllowed() {
    return (
        <Auth0Redirects
            errorText={"Akto isn't enabled for your company yet"}
            bodyText={"Sign-ups from your email domain aren't enabled yet. Contact sales@akto.io to get access."}
        />
    )
}

export default PageDomainNotAllowed
