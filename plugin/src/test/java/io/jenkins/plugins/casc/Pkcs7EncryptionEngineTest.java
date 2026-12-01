package io.jenkins.plugins.casc;

import static io.jenkins.plugins.casc.impl.Pkcs7EncryptionEngine.KEY_PROP;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.writeString;
import static java.util.Base64.getEncoder;
import static java.util.Base64.getMimeEncoder;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.jenkins.plugins.casc.impl.Pkcs7EncryptionEngine;
import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.cms.CMSAlgorithm;
import org.bouncycastle.cms.CMSEnvelopedData;
import org.bouncycastle.cms.CMSEnvelopedDataGenerator;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.jcajce.JceCMSContentEncryptorBuilder;
import org.bouncycastle.cms.jcajce.JceKeyTransRecipientInfoGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class Pkcs7EncryptionEngineTest {

    private static final String SECRET = "pkcs7-test-secret";

    @TempDir
    Path tempDir;

    private KeyPair keyPair;
    private Path keyFile;
    private String originalKeyProperty;
    private Pkcs7EncryptionEngine engine;

    @BeforeEach
    void setUp() throws Exception {
        originalKeyProperty = System.getProperty(KEY_PROP);

        keyPair = generateKeyPair();
        keyFile = tempDir.resolve("private-key.pem");

        writePrivateKeys(keyFile, keyPair.getPrivate());
        System.setProperty(KEY_PROP, keyFile.toAbsolutePath().toString());

        engine = new Pkcs7EncryptionEngine();
    }

    @AfterEach
    void tearDown() {
        if (originalKeyProperty == null) {
            System.clearProperty(KEY_PROP);
        } else {
            System.setProperty(KEY_PROP, originalKeyProperty);
        }
    }

    @Test
    void returnsExpectedEngineId() {
        assertThat(engine.getId(), equalTo("pkcs7"));
    }

    @Test
    void decryptsValidAes256CmsPayload() throws Exception {
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), CMSAlgorithm.AES256_CBC, keyPair.getPublic());

        String decrypted = engine.decrypt(encrypted, null);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void decryptsValidAes128CmsPayload() throws Exception {
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), CMSAlgorithm.AES128_CBC, keyPair.getPublic());

        String decrypted = engine.decrypt(encrypted, null);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void decryptsWhenMatchingRecipientIsNotFirst() throws Exception {
        KeyPair anotherKeyPair = generateKeyPair();

        String encrypted = encryptCms(
                SECRET.getBytes(UTF_8), CMSAlgorithm.AES256_CBC, anotherKeyPair.getPublic(), keyPair.getPublic());

        String decrypted = engine.decrypt(encrypted, null);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void triesAllConfiguredPrivateKeys() throws Exception {
        KeyPair anotherKeyPair = generateKeyPair();

        writePrivateKeys(keyFile, anotherKeyPair.getPrivate(), keyPair.getPrivate());

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), CMSAlgorithm.AES256_CBC, keyPair.getPublic());

        String decrypted = engine.decrypt(encrypted, null);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void rejectsNullPayload() {
        assertThrows(IllegalArgumentException.class, () -> engine.decrypt(null, null));
    }

    @Test
    void rejectsEmptyPayload() {
        assertThrows(IllegalArgumentException.class, () -> engine.decrypt("", null));
    }

    @Test
    void rejectsBlankPayload() {
        assertThrows(IllegalArgumentException.class, () -> engine.decrypt("   ", null));
    }

    @Test
    void rejectsPayloadContainingWhitespace() {
        String encrypted = "AAAA BBBB";

        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("whitespace"));
    }

    @Test
    void rejectsPayloadExceedingMaximumSize() {
        String encrypted = "A".repeat(14 * 1024 * 1024);

        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("maximum allowed size"));
    }

    @Test
    void rejectsInvalidBase64Payload() {
        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt("not-valid-base64!", null));

        assertThat(exception.getMessage(), containsString("Base64"));
    }

    @Test
    void rejectsMalformedCmsPayload() {
        String malformed = getEncoder().encodeToString("this is not a CMS message".getBytes(UTF_8));

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(malformed, null));

        assertThat(exception.getMessage(), containsString("parse CMS"));
    }

    @Test
    void rejectsUnsupportedContentEncryptionAlgorithm() throws Exception {
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), CMSAlgorithm.AES192_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("Unsupported CMS content encryption algorithm"));
    }

    @Test
    void failsWhenNoConfiguredPrivateKeyMatchesRecipient() throws Exception {
        KeyPair anotherKeyPair = generateKeyPair();

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), CMSAlgorithm.AES256_CBC, keyPair.getPublic());

        writePrivateKeys(keyFile, anotherKeyPair.getPrivate());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("No configured RSA private key"));
    }

    @Test
    void rejectsInvalidUtf8Plaintext() throws Exception {
        byte[] invalidUtf8 = new byte[] {(byte) 0xC3, (byte) 0x28};

        String encrypted = encryptCms(invalidUtf8, CMSAlgorithm.AES256_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("valid UTF-8"));
    }

    @Test
    void reloadsPrivateKeysWhenKeyFileChanges() throws Exception {
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), CMSAlgorithm.AES256_CBC, keyPair.getPublic());

        assertThat(engine.decrypt(encrypted, null), equalTo(SECRET));

        KeyPair replacementKeyPair = generateKeyPair();
        writePrivateKeys(keyFile, replacementKeyPair.getPrivate());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("No configured RSA private key"));
    }

    @Test
    void rejectsKeyFileContainingInvalidPem() throws Exception {
        writeString(keyFile, "not a valid private key");

        GeneralSecurityException exception = assertThrows(
                GeneralSecurityException.class,
                () -> engine.decrypt(
                        encryptCms(SECRET.getBytes(UTF_8), CMSAlgorithm.AES256_CBC, keyPair.getPublic()), null));

        assertThat(exception.getMessage(), containsString("Failed to load configured PKCS#8 RSA private keys"));
    }

    @Test
    void rejectsMissingPrivateKeyFile() throws Exception {
        System.setProperty(
                KEY_PROP,
                tempDir.resolve("missing-private-key.pem").toAbsolutePath().toString());

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), CMSAlgorithm.AES256_CBC, keyPair.getPublic());

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("does not exist"));
    }

    private static KeyPair generateKeyPair() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String encryptCms(
            byte[] plaintext, ASN1ObjectIdentifier encryptionAlgorithm, PublicKey... recipientPublicKeys)
            throws Exception {

        CMSEnvelopedDataGenerator generator = new CMSEnvelopedDataGenerator();

        int recipientIndex = 1;

        for (PublicKey recipientPublicKey : recipientPublicKeys) {
            generator.addRecipientInfoGenerator(
                    new JceKeyTransRecipientInfoGenerator(new byte[] {(byte) recipientIndex++}, recipientPublicKey));
        }

        CMSEnvelopedData envelopedData = generator.generate(
                new CMSProcessableByteArray(plaintext), new JceCMSContentEncryptorBuilder(encryptionAlgorithm).build());

        return getEncoder().encodeToString(envelopedData.getEncoded());
    }

    private static void writePrivateKeys(Path path, PrivateKey... privateKeys) throws IOException {

        StringBuilder pem = new StringBuilder();

        for (PrivateKey privateKey : privateKeys) {
            String encodedKey = getMimeEncoder(64, new byte[] {'\n'}).encodeToString(privateKey.getEncoded());

            pem.append("-----BEGIN PRIVATE KEY-----\n").append(encodedKey).append("\n-----END PRIVATE KEY-----\n");
        }

        writeString(path, pem.toString(), UTF_8);
    }
}
