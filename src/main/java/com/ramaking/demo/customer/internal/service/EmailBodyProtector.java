package com.ramaking.demo.customer.internal.service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

public final class EmailBodyProtector {
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public EmailBodyProtector(String encryptionKey) {
        if (encryptionKey == null || encryptionKey.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("app.email.encryption-key must be at least 32 bytes");
        }
        byte[] secret = encryptionKey.getBytes(StandardCharsets.UTF_8);
        this.key = new SecretKeySpec(java.util.Arrays.copyOf(secret, 32), "AES");
    }

    public String encrypt(String body) {
        try {
            byte[] iv = new byte[12]; random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] ciphertext = cipher.doFinal(body.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(iv) + "."
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(ciphertext);
        } catch (Exception ex) { throw new IllegalStateException("Unable to protect email payload", ex); }
    }

    public String decrypt(String protectedBody) {
        try {
            String[] parts = protectedBody.split("\\.", 2);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128,
                    Base64.getUrlDecoder().decode(parts[0])));
            return new String(cipher.doFinal(Base64.getUrlDecoder().decode(parts[1])), StandardCharsets.UTF_8);
        } catch (Exception ex) { throw new IllegalStateException("Unable to unprotect email payload", ex); }
    }
}
