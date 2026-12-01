package com.tools0.crypto;

import com.tools0.config.Tools0Properties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Encrypts stored grants with AES-256-GCM. Output is base64(nonce || ciphertext) with a
 * fresh random 12-byte nonce per call. Never logs keys or plaintext.
 *
 * <p>Key rotation: {@code TOOLS0_ENCRYPTION_KEY_PREVIOUS} (optional, same format) is the key being retired.
 * {@link #decrypt} tries the current key first and then the previous one; {@link #encrypt} always uses the current
 * key. {@link KeyRotation} rewrites every stored value under the current key at startup while a previous key is set.
 */
@Component
public class TokenCipher {

    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private static final Logger log = LoggerFactory.getLogger(TokenCipher.class);

    /** Which key a stored value decrypts with. */
    public enum KeyMatch { CURRENT, PREVIOUS, NONE }

    private final SecretKeySpec key;
    private final SecretKeySpec previous;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public TokenCipher(Tools0Properties props) {
        this(props.encryptionKey(), props.encryptionKeyPrevious());
    }

    /** @param base64Key base64 of 32 bytes; anything else leaves the cipher unavailable. */
    public TokenCipher(String base64Key) {
        this(base64Key, null);
    }

    /**
     * @param base64Key         the current key: base64 of 32 bytes; anything else leaves the cipher unavailable
     * @param previousBase64Key the key being retired (may be null); only ever used to decrypt
     */
    public TokenCipher(String base64Key, String previousBase64Key) {
        this.key = parse(base64Key);
        this.previous = parse(previousBase64Key);
        if (previous == null && previousBase64Key != null && !previousBase64Key.isBlank()) {
            log.warn("TOOLS0_ENCRYPTION_KEY_PREVIOUS is set but is not 32 base64-encoded bytes; it is ignored");
        }
    }

    /** True when a valid previous key (TOOLS0_ENCRYPTION_KEY_PREVIOUS) is configured. */
    public boolean hasPreviousKey() {
        return previous != null;
    }

    /** False when TOOLS0_ENCRYPTION_KEY is missing or is not base64 of exactly 32 bytes. */
    public boolean available() {
        return key != null;
    }

    public String encrypt(String plaintext) {
        requireKey();
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[nonce.length + encrypted.length];
            System.arraycopy(nonce, 0, out, 0, nonce.length);
            System.arraycopy(encrypted, 0, out, nonce.length, encrypted.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    /**
     * Decrypts with the current key, or else with the previous key when one is configured. Throws
     * {@link IllegalArgumentException} when the value was produced with neither key or was altered.
     */
    public String decrypt(String encoded) {
        requireKey();
        String plain = tryDecrypt(key, encoded);
        if (plain == null && previous != null) {
            plain = tryDecrypt(previous, encoded);
        }
        if (plain == null) {
            // No cause attached: nothing about the key or the value belongs in a log.
            throw new IllegalArgumentException("Stored value cannot be decrypted");
        }
        return plain;
    }

    /** Which configured key decrypts this value; {@link KeyMatch#NONE} when neither does. Never throws for bad input. */
    public KeyMatch keyFor(String encoded) {
        requireKey();
        if (tryDecrypt(key, encoded) != null) {
            return KeyMatch.CURRENT;
        }
        if (previous != null && tryDecrypt(previous, encoded) != null) {
            return KeyMatch.PREVIOUS;
        }
        return KeyMatch.NONE;
    }

    /** The plaintext, or null when this key cannot decrypt the value (wrong key, altered, not base64, too short). */
    private static String tryDecrypt(SecretKeySpec with, String encoded) {
        if (encoded == null) {
            return null;
        }
        try {
            byte[] in = Base64.getDecoder().decode(encoded);
            if (in.length <= NONCE_BYTES) {
                return null;
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, with, new GCMParameterSpec(TAG_BITS, in, 0, NONCE_BYTES));
            byte[] plain = cipher.doFinal(in, NONCE_BYTES, in.length - NONCE_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return null;
        }
    }

    private void requireKey() {
        if (key == null) {
            throw new IllegalStateException("TOOLS0_ENCRYPTION_KEY is not set to 32 base64-encoded bytes");
        }
    }

    private static SecretKeySpec parse(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            return null;
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (bytes.length != KEY_BYTES) {
            return null;
        }
        SecretKeySpec spec = new SecretKeySpec(bytes, "AES");
        Arrays.fill(bytes, (byte) 0);
        return spec;
    }
}
