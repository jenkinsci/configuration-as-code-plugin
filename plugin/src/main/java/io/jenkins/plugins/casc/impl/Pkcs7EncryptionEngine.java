package io.jenkins.plugins.casc.impl;

import static java.util.Base64.getDecoder;
import static jenkins.security.FIPS140.useCompliantAlgorithms;

import hudson.Extension;
import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.encryption.DecryptionEngine;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.bouncycastle.cms.CMSEnvelopedData;
import org.bouncycastle.cms.CMSException;
import org.bouncycastle.cms.KeyTransRecipientInformation;
import org.bouncycastle.cms.RecipientInformation;
import org.bouncycastle.cms.jcajce.JceKeyTransEnvelopedRecipient;

/**
 * Decrypts CMS EnvelopedData payloads using externally configured RSA private keys.
 *
 * <p>Payload format: Base64-encoded CMS EnvelopedData.
 *
 * <p>Supported recipient type: RSA KeyTransRecipientInfo.
 *
 * <p>Supported content encryption algorithms:
 * AES-128-CBC and AES-256-CBC.
 *
 * <p>Private keys must be unencrypted PKCS#8 RSA PEM blocks.
 * Multiple private keys can be concatenated in one file.
 *
 * <p>This implementation returns UTF-8 strings. Binary secrets must be
 * Base64-encoded before encryption.
 */
@Extension
public class Pkcs7EncryptionEngine extends DecryptionEngine {

    public static final String KEY_ENV = "CASC_DECRYPTION_PKCS7_KEY_FILE";
    public static final String KEY_PROP = "casc.decryption.pkcs7.key.file";

    private static final int MAX_CMS_SIZE_BYTES = 10 * 1024 * 1024;

    private static final int MAX_CMS_BASE64_SIZE = (int) ((((long) MAX_CMS_SIZE_BYTES + 2) / 3) * 4);

    // AES-128-CBC and AES-256-CBC.
    private static final Set<String> ALLOWED_CONTENT_ENCRYPTION_ALGORITHMS =
            Set.of("2.16.840.1.101.3.4.1.2", "2.16.840.1.101.3.4.1.42");

    // rsaEncryption and RSAES-OAEP.
    private static final Set<String> ALLOWED_KEY_ENCRYPTION_ALGORITHMS =
            Set.of("1.2.840.113549.1.1.1", "1.2.840.113549.1.1.7");

    private final DecryptionKeyFileLoader<List<PrivateKey>> keyFileLoader = new DecryptionKeyFileLoader<>(
            "PKCS#7 private",
            KEY_PROP,
            KEY_ENV,
            "configuration-as-code.decryption.pkcs7.keyFile",
            context -> {
                if (context == null
                        || context.getDecryption() == null
                        || context.getDecryption().getPkcs7() == null) {
                    return null;
                }
                return context.getDecryption().getPkcs7().getKeyFile();
            },
            true);

    @Override
    public String getId() {
        return "pkcs7";
    }

    @Override
    public String decrypt(String encryptedData, ConfigurationContext context)
            throws GeneralSecurityException, IOException {

        if (encryptedData == null || encryptedData.isBlank()) {
            throw new IllegalArgumentException("PKCS#7 payload must not be empty.");
        }

        if (encryptedData.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException(
                    "PKCS#7 payload must not contain whitespace. " + "Use a single-line Base64-encoded CMS payload.");
        }

        if (encryptedData.length() > MAX_CMS_BASE64_SIZE) {
            throw new IllegalArgumentException("PKCS#7 payload exceeds the maximum allowed size.");
        }

        byte[] cmsBytes;

        try {
            cmsBytes = getDecoder().decode(encryptedData);
        } catch (IllegalArgumentException e) {
            throw new GeneralSecurityException("PKCS#7 payload is not valid Base64.");
        }

        CMSEnvelopedData envelopedData;

        try {
            envelopedData = new CMSEnvelopedData(cmsBytes);
        } catch (CMSException e) {
            throw new GeneralSecurityException("Failed to parse CMS EnvelopedData payload.");
        }

        validateContentEncryptionAlgorithm(envelopedData);

        List<PrivateKey> privateKeys = getPrivateKeys(context);

        Collection<RecipientInformation> recipients =
                envelopedData.getRecipientInfos().getRecipients();

        boolean skippedFipsDisallowedRecipient = false;

        for (RecipientInformation recipient : recipients) {

            if (!(recipient instanceof KeyTransRecipientInformation)) {
                continue;
            }

            String keyEncryptionAlgorithm = recipient.getKeyEncryptionAlgOID();

            if (useCompliantAlgorithms() && "1.2.840.113549.1.1.1".equals(keyEncryptionAlgorithm)) {
                skippedFipsDisallowedRecipient = true;
                continue;
            }

            if (!ALLOWED_KEY_ENCRYPTION_ALGORITHMS.contains(keyEncryptionAlgorithm)) {
                continue;
            }

            for (PrivateKey privateKey : privateKeys) {
                try {
                    byte[] plaintext = recipient.getContent(
                            new JceKeyTransEnvelopedRecipient(privateKey).setKeySizeValidation(true));

                    return decodeUtf8(plaintext);

                } catch (CMSException ignored) {
                }
            }
        }

        if (skippedFipsDisallowedRecipient) {
            throw new GeneralSecurityException(
                    "PKCS#7 decryption failed. RSA PKCS#1 v1.5 key transport is not supported "
                            + "in FIPS 140 compliance mode. Use RSAES-OAEP instead.");
        }

        throw new GeneralSecurityException("PKCS#7 decryption failed. No configured RSA private key "
                + "could decrypt a supported CMS recipient.");
    }

    private void validateContentEncryptionAlgorithm(CMSEnvelopedData envelopedData) throws GeneralSecurityException {

        String algorithm = envelopedData.getEncryptionAlgOID();

        if (!ALLOWED_CONTENT_ENCRYPTION_ALGORITHMS.contains(algorithm)) {
            throw new GeneralSecurityException("Unsupported CMS content encryption algorithm.");
        }
    }

    private String decodeUtf8(byte[] plaintext) throws GeneralSecurityException {
        return DecryptionUtils.decodeUtf8(plaintext, "Decrypted PKCS#7 payload is not valid UTF-8.");
    }

    private List<PrivateKey> getPrivateKeys(ConfigurationContext context) throws GeneralSecurityException, IOException {
        try {
            return keyFileLoader.load(context, keyPem -> List.copyOf(parsePrivateKeys(keyPem)));
        } catch (DecryptionKeyFileLoadingException e) {
            throw new GeneralSecurityException("Failed to load the decryption key file. " + e.getMessage(), e);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new GeneralSecurityException(
                    "Failed to load configured PKCS#8 RSA private keys. " + e.getMessage(), e);
        }
    }

    private List<PrivateKey> parsePrivateKeys(String keyPem) throws GeneralSecurityException {

        List<PrivateKey> keys = new ArrayList<>();

        String beginMarker = "-----BEGIN PRIVATE KEY-----";
        String endMarker = "-----END PRIVATE KEY-----";

        String remaining = keyPem.trim();

        while (!remaining.isEmpty()) {

            if (remaining.startsWith("-----BEGIN RSA PRIVATE KEY-----")) {
                throw new IllegalArgumentException("Traditional PKCS#1 RSA private keys are not supported. "
                        + "Convert the key to unencrypted PKCS#8 format.");
            }

            if (!remaining.startsWith(beginMarker)) {
                throw new IllegalArgumentException("Unexpected content outside a PKCS#8 PEM block.");
            }

            int endIndex = remaining.indexOf(endMarker);

            if (endIndex == -1) {
                throw new IllegalArgumentException("Incomplete PKCS#8 PEM block.");
            }

            String base64Key =
                    remaining.substring(beginMarker.length(), endIndex).replaceAll("\\s+", "");

            byte[] encodedKey = getDecoder().decode(base64Key);

            PKCS8EncodedKeySpec keySpec = new PKCS8EncodedKeySpec(encodedKey);

            PrivateKey privateKey;
            try {
                privateKey = KeyFactory.getInstance("RSA").generatePrivate(keySpec);
            } catch (InvalidKeySpecException e) {
                throw new GeneralSecurityException(
                        "Invalid or unsupported private key. Only unencrypted PKCS#8 RSA keys are supported.", e);
            }

            if (!(privateKey instanceof RSAPrivateKey rsaKey) || !"RSA".equals(rsaKey.getAlgorithm())) {
                throw new GeneralSecurityException("Only RSA private keys are supported.");
            }

            if (rsaKey.getModulus().bitLength() < 2048) {
                throw new IllegalArgumentException("RSA private keys must be at least 2048 bits.");
            }

            keys.add(rsaKey);

            remaining = remaining.substring(endIndex + endMarker.length()).trim();
        }

        if (keys.isEmpty()) {
            throw new IllegalArgumentException("No PKCS#8 RSA private keys were found.");
        }

        return keys;
    }
}
