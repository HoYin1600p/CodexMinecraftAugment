package com.hoyin1600p.cma.edition.observation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretFieldPolicyTest {
    @Test
    void redactsSecretLabelsAndModFieldClasses() {
        assertTrue(SecretFieldPolicy.isSecret(false, "EditBox", "API key", "example", "example"));
        assertTrue(SecretFieldPolicy.isSecret(true, "example.Controls$PasswordBox", "", "example", "example"));
        assertTrue(SecretFieldPolicy.isSecret(false, "EditBox", "PIN", "1234", "1234"));
    }

    @Test
    void detectsMaskingEvenWithoutASensitiveName() {
        assertTrue(SecretFieldPolicy.isSecret(false, "EditBox", "Account", "example", "*******"));
        assertFalse(SecretFieldPolicy.isSecret(false, "EditBox", "Search", "stone", "stone"));
        assertFalse(SecretFieldPolicy.isSecret(false, "EditBox", "Search", "", ""));
    }

    @Test
    void classPolicyUsesTheSimpleClassName() {
        assertFalse(SecretFieldPolicy.isSecret(true, "example.authentication.SearchBox", "Search", "stone", "stone"));
        assertTrue(SecretFieldPolicy.isSecret(true, "example.SearchBox$MaskedField", "", "value", null));
    }
}
