package io.jenkins.plugins.casc.impl;

import static java.nio.ByteBuffer.wrap;
import static java.nio.charset.CodingErrorAction.REPORT;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.Base64.getDecoder;

import hudson.Extension;
import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.encryption.DecryptionEngine;
import io.jenkins.plugins.casc.model.Scalar;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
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

    private static final long MAX_KEY_FILE_SIZE_BYTES = 65536;

    private static final int MAX_CMS_SIZE_BYTES = 10 * 1024 * 1024;

    private static final int MAX_CMS_BASE64_SIZE = (int) ((((long) MAX_CMS_SIZE_BYTES + 2) / 3) * 4);

    // AES-128-CBC and AES-256-CBC.
    private static final Set<String> ALLOWED_CONTENT_ENCRYPTION_ALGORITHMS =
            Set.of("2.16.840.1.101.3.4.1.2", "2.16.840.1.101.3.4.1.42");

    // rsaEncryption and RSAES-OAEP.
    private static final Set<String> ALLOWED_KEY_ENCRYPTION_ALGORITHMS =
            Set.of("1.2.840.113549.1.1.1", "1.2.840.113549.1.1.7");

    private transient List<PrivateKey> cachedPrivateKeys;
    private transient byte[] cachedContentHash;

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

        if (cmsBytes.length == 0 || cmsBytes.length > MAX_CMS_SIZE_BYTES) {
            throw new GeneralSecurityException("PKCS#7 payload has an invalid size.");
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

        for (RecipientInformation recipient : recipients) {

            if (!(recipient instanceof KeyTransRecipientInformation)) {
                continue;
            }

            if (!ALLOWED_KEY_ENCRYPTION_ALGORITHMS.contains(recipient.getKeyEncryptionAlgOID())) {
                continue;
            }

            for (PrivateKey privateKey : privateKeys) {
                try {
                    byte[] plaintext = recipient.getContent(new JceKeyTransEnvelopedRecipient(privateKey));

                    return decodeUtf8(plaintext);

                } catch (CMSException ignored) {
                }
            }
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
        CharsetDecoder decoder = UTF_8.newDecoder().onMalformedInput(REPORT).onUnmappableCharacter(REPORT);

        try {
            return decoder.decode(wrap(plaintext)).toString();
        } catch (CharacterCodingException e) {
            throw new GeneralSecurityException("Decrypted PKCS#7 payload is not valid UTF-8.");
        }
    }

    private synchronized List<PrivateKey> getPrivateKeys(ConfigurationContext context)
            throws GeneralSecurityException, IOException {

        File keyFile = resolveKeyFile(context);

        byte[] keyBytes;

        try (InputStream input = Files.newInputStream(keyFile.toPath())) {
            keyBytes = input.readNBytes((int) MAX_KEY_FILE_SIZE_BYTES + 1);
        }

        if (keyBytes.length > MAX_KEY_FILE_SIZE_BYTES) {
            throw new GeneralSecurityException("PKCS#7 private key file exceeds the maximum allowed size.");
        }

        byte[] newHash = MessageDigest.getInstance("SHA-256").digest(keyBytes);

        if (cachedPrivateKeys != null && Arrays.equals(newHash, cachedContentHash)) {
            return cachedPrivateKeys;
        }

        try {
            String keyPem = new String(keyBytes, UTF_8).trim();

            if (keyPem.startsWith("\uFEFF")) {
                keyPem = keyPem.substring(1);
            }

            List<PrivateKey> parsedKeys = parsePrivateKeys(keyPem);

            cachedPrivateKeys = List.copyOf(parsedKeys);
            cachedContentHash = newHash;

            return cachedPrivateKeys;

        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new GeneralSecurityException("Failed to load configured PKCS#8 RSA private keys.");
        }
    }

    private File resolveKeyFile(ConfigurationContext context) {

        String keyPath = System.getProperty(KEY_PROP);
        String source = "system property '" + KEY_PROP + "'";

        if (keyPath == null || keyPath.isBlank()) {
            keyPath = System.getenv(KEY_ENV);
            source = "environment variable '" + KEY_ENV + "'";
        }

        ConfigurationContext.DecryptionConfiguration decryption = context == null ? null : context.getDecryption();

        ConfigurationContext.Pkcs7Configuration pkcs7 = decryption == null ? null : decryption.getPkcs7();

        if ((keyPath == null || keyPath.isBlank()) && pkcs7 != null) {
            keyPath = pkcs7.getKeyFile();
            source = "YAML 'configuration-as-code.decryption.pkcs7.keyFile'";
        }

        if (keyPath == null || keyPath.isBlank()) {
            throw new IllegalStateException("PKCS#7 private key file is not configured. Set either "
                    + "the system property '" + KEY_PROP + "', the "
                    + "environment variable '" + KEY_ENV + "', or "
                    + "configure 'configuration-as-code.decryption.pkcs7.keyFile'.");
        }

        if (context != null && pkcs7 != null && !source.startsWith("YAML ")) {
            context.warning(
                    new Scalar(keyPath),
                    source + " overrides YAML " + "'configuration-as-code.decryption.pkcs7.keyFile'.");
        }

        File keyFile = new File(keyPath);

        if (!keyFile.isAbsolute()) {
            throw new IllegalStateException("PKCS#7 private key file path must be absolute.");
        }

        if (!keyFile.exists() || !keyFile.isFile() || !keyFile.canRead()) {
            throw new IllegalStateException("PKCS#7 private key file does not exist, is not a regular file, "
                    + "or is not readable: " + keyFile.getAbsolutePath());
        }

        return keyFile;
    }

    private List<PrivateKey> parsePrivateKeys(String keyPem) throws GeneralSecurityException {

        List<PrivateKey> keys = new ArrayList<>();

        String beginMarker = "-----BEGIN PRIVATE KEY-----";
        String endMarker = "-----END PRIVATE KEY-----";

        String remaining = keyPem.trim();

        while (!remaining.isEmpty()) {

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

            PrivateKey privateKey = KeyFactory.getInstance("RSA").generatePrivate(keySpec);

            if (!(privateKey instanceof RSAPrivateCrtKey rsaKey)) {
                throw new IllegalArgumentException("The configured private key is not an RSA CRT key.");
            }

            if (rsaKey.getModulus().bitLength() < 2048) {
                throw new IllegalArgumentException("RSA private keys must be at least 2048 bits.");
            }

            keys.add(privateKey);

            remaining = remaining.substring(endIndex + endMarker.length()).trim();
        }

        if (keys.isEmpty()) {
            throw new IllegalArgumentException("No PKCS#8 RSA private keys were found.");
        }

        return keys;
    }
}
