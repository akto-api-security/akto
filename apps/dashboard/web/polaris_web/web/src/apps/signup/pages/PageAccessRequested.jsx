import React from 'react'
import Auth0Redirects from '../components/Auth0Redirects'

// shown when the Auth0 post-login Action stops a sign-up whose email domain is not enabled yet
function PageAccessRequested() {
    return (
        <Auth0Redirects
            errorText={"Thanks for your interest"}
            bodyText={"We'll be in touch to set up your workspace. Need it sooner? Contact us."}
            showContactSupport
        />
    )
}

export default PageAccessRequested
