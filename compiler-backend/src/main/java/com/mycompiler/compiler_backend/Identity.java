package com.mycompiler.compiler_backend;

import org.springframework.security.authentication.AnonymousAuthenticationToken;

import java.security.Principal;

public final class Identity {

    private Identity() {}

    // The email of the logged-in person, or null for a guest
    public static String emailOf(Principal principal) {
        if (principal == null || principal instanceof AnonymousAuthenticationToken) return null;
        return principal.getName();
    }
}