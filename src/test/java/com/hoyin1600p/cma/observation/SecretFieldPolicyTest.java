package com.hoyin1600p.cma.observation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretFieldPolicyTest {
    @Test
    void maskedModSubclassIsSecret() {
        assertTrue(SecretFieldPolicy.isSecret(true, "com.example.hydrate.client.MaskedEditBox", "", "abc123", "abc123"));
        assertTrue(SecretFieldPolicy.isSecret(true, "com.example.ui.Screens$PasswordField", "", "pw", "pw"));
    }

    @Test
    void vanillaClassNameAloneIsNotSecret() {
        assertFalse(SecretFieldPolicy.isSecret(false, "net.minecraft.client.gui.components.EditBox", "Search", "diamond", "diamond"));
        assertFalse(SecretFieldPolicy.isSecret(true, "com.example.SearchBox", "World name", "New World", "New World"));
    }

    @Test
    void labelNamingASecretIsSecret() {
        assertTrue(SecretFieldPolicy.isSecret(false, "x", "OAuth token", "v", "v"));
        assertTrue(SecretFieldPolicy.isSecret(false, "x", "Server password", "v", "v"));
        assertTrue(SecretFieldPolicy.isSecret(false, "x", "API key", "v", "v"));
    }

    @Test
    void formatterThatMasksTheValueIsSecret() {
        assertTrue(SecretFieldPolicy.isSecret(false, "x", "", "hunter2", "•••••••"));
        assertFalse(SecretFieldPolicy.isSecret(false, "x", "", "/give @s stone", "/give @s stone"));
        assertFalse(SecretFieldPolicy.isSecret(false, "x", "", "", "***"));
        assertFalse(SecretFieldPolicy.isSecret(false, "x", "", "text", null));
    }
}
