package com.samadhanpoint.security;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import static org.junit.jupiter.api.Assertions.*;

class PasswordHasherTest {
    @Test
    void pbkdf2HashesUseUniqueSaltsAndVerify() {
        String h1 = PasswordHasher.hash("Secret@123");
        String h2 = PasswordHasher.hash("Secret@123");
        assertNotEquals(h1, h2);
        assertTrue(h1.startsWith("pbkdf2$"));
        assertTrue(PasswordHasher.matches("Secret@123", h1));
        assertFalse(PasswordHasher.matches("Wrong@123", h1));
        assertFalse(PasswordHasher.needsUpgrade(h1));
    }

    @Test
    void legacySha256HashesAreVerifiedAndFlaggedForUpgrade() throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest("Legacy@123".getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        String legacy = sb.toString();

        assertTrue(PasswordHasher.matches("Legacy@123", legacy));
        assertFalse(PasswordHasher.matches("Other@123", legacy));
        assertTrue(PasswordHasher.needsUpgrade(legacy));
    }

    @Test
    void nullOrBlankInputsReturnFalse() {
        assertFalse(PasswordHasher.matches("pass", null));
        assertFalse(PasswordHasher.matches("pass", ""));
        assertFalse(PasswordHasher.matches(null, PasswordHasher.hash("pass")));
    }
}
