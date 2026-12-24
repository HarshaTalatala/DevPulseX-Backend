package com.devpulsex.service;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import com.devpulsex.exception.OAuthAccountConflictException;
import com.devpulsex.model.User;

/**
 * Decides whether an OAuth identity may be attached to an account found by email.
 *
 * Password registration does not verify email ownership, so a matching email alone
 * proves nothing: someone could pre-register a victim's address and keep password
 * access after the victim signs in with OAuth. Linking therefore needs either an
 * account whose email a provider already verified, or a session on that account.
 */
@Component
public class OAuthAccountLinkPolicy {

    public void requireLinkAllowed(User existing, Object currentProviderId, String provider, Authentication authentication) {
        if (currentProviderId != null) {
            throw new OAuthAccountConflictException(
                    "This account is already linked to a different " + provider + " account.");
        }
        boolean emailVerifiedByProvider = existing.getGithubId() != null || existing.getGoogleId() != null;
        boolean signedInAsOwner = authentication != null
                && authentication.isAuthenticated()
                && existing.getEmail().equalsIgnoreCase(authentication.getName());
        if (!emailVerifiedByProvider && !signedInAsOwner) {
            throw new OAuthAccountConflictException("An account with this email already exists. "
                    + "Please sign in with your password. You can then connect GitHub from the dashboard.");
        }
    }
}
