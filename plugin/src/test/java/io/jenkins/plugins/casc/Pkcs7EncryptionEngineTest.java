package io.jenkins.plugins.casc;

import static io.jenkins.plugins.casc.impl.Pkcs7EncryptionEngine.KEY_ENV;
import static io.jenkins.plugins.casc.impl.Pkcs7EncryptionEngine.KEY_PROP;
import static java.lang.System.clearProperty;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.readString;
import static java.nio.file.Files.write;
import static java.nio.file.Files.writeString;
import static java.util.Base64.getDecoder;
import static java.util.Base64.getEncoder;
import static java.util.Base64.getMimeEncoder;
import static org.bouncycastle.cms.CMSAlgorithm.AES192_CBC;
import static org.bouncycastle.cms.CMSAlgorithm.AES256_CBC;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.jenkins.plugins.casc.ConfigurationContext.DecryptionConfiguration;
import io.jenkins.plugins.casc.ConfigurationContext.Pkcs7Configuration;
import io.jenkins.plugins.casc.impl.Pkcs7EncryptionEngine;
import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.DERNull;
import org.bouncycastle.asn1.cms.ContentInfo;
import org.bouncycastle.asn1.cms.EncryptedContentInfo;
import org.bouncycastle.asn1.cms.EnvelopedData;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.cms.CMSAlgorithm;
import org.bouncycastle.cms.CMSEnvelopedData;
import org.bouncycastle.cms.CMSEnvelopedDataGenerator;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.KeyTransRecipientInfoGenerator;
import org.bouncycastle.cms.jcajce.JceCMSContentEncryptorBuilder;
import org.bouncycastle.cms.jcajce.JceKEKRecipientInfoGenerator;
import org.bouncycastle.cms.jcajce.JceKeyTransRecipientInfoGenerator;
import org.bouncycastle.operator.AsymmetricKeyWrapper;
import org.bouncycastle.operator.GenericKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;

@ExtendWith(SystemStubsExtension.class)
class Pkcs7EncryptionEngineTest {

    private static final String SECRET = "pkcs7-test-secret";

    @SystemStub
    private EnvironmentVariables environmentVariables = new EnvironmentVariables();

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
            clearProperty(KEY_PROP);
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
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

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
    void decryptsOpenSslAes128CbcWithRsaPkcs1V15() throws Exception {
        assertThat(decryptOpenSslFixture("aes128-rsa-v15.der"), equalTo(openSslFixturePlaintext()));
    }

    @Test
    void decryptsOpenSslAes256CbcWithRsaPkcs1V15() throws Exception {
        assertThat(decryptOpenSslFixture("aes256-rsa-v15.der"), equalTo(openSslFixturePlaintext()));
    }

    @Test
    void decryptsOpenSslAes128CbcWithRsaOaepSha256() throws Exception {
        assertThat(decryptOpenSslFixture("aes128-rsa-oaep-sha256.der"), equalTo(openSslFixturePlaintext()));
    }

    @Test
    void decryptsOpenSslAes256CbcWithRsaOaepSha256() throws Exception {
        assertThat(decryptOpenSslFixture("aes256-rsa-oaep-sha256.der"), equalTo(openSslFixturePlaintext()));
    }

    @Test
    void decryptsWhenMatchingRecipientIsNotFirst() throws Exception {
        KeyPair anotherKeyPair = generateKeyPair();

        String encrypted =
                encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, anotherKeyPair.getPublic(), keyPair.getPublic());

        String decrypted = engine.decrypt(encrypted, null);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void triesAllConfiguredPrivateKeys() throws Exception {
        KeyPair anotherKeyPair = generateKeyPair();

        writePrivateKeys(keyFile, anotherKeyPair.getPrivate(), keyPair.getPrivate());

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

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
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES192_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("Unsupported CMS content encryption algorithm"));
    }

    @Test
    void failsWhenNoConfiguredPrivateKeyMatchesRecipient() throws Exception {
        KeyPair anotherKeyPair = generateKeyPair();

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        writePrivateKeys(keyFile, anotherKeyPair.getPrivate());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("No configured RSA private key"));
    }

    @Test
    void rejectsInvalidUtf8Plaintext() throws Exception {
        byte[] invalidUtf8 = new byte[] {(byte) 0xC3, (byte) 0x28};

        String encrypted = encryptCms(invalidUtf8, AES256_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("valid UTF-8"));
    }

    @Test
    void rejectsInvalidUtf8KeyFileAsLoadingFailure() throws Exception {
        write(keyFile, new byte[] {(byte) 0xC3, 0x28});

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));
        assertThat(exception.getMessage(), containsString("Failed to load the decryption key file."));
        assertThat(exception.getMessage(), containsString("not valid UTF-8"));
    }

    @Test
    void reloadsPrivateKeysWhenKeyFileChanges() throws Exception {
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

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
                () -> engine.decrypt(encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic()), null));

        assertThat(exception.getMessage(), containsString("Failed to load configured PKCS#8 RSA private keys"));
    }

    @Test
    void rejectsMissingPrivateKeyFile() throws Exception {
        System.setProperty(
                KEY_PROP,
                tempDir.resolve("missing-private-key.pem").toAbsolutePath().toString());

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("does not exist"));
    }

    @Test
    void getsAndSetsPkcs7Configuration() {
        ConfigurationContext context = new ConfigurationContext(null);
        DecryptionConfiguration decryption = context.getDecryption();

        assertNull(decryption.getPkcs7());

        String absoluteKeyFile =
                tempDir.resolve("private-key.pem").toAbsolutePath().toString();
        Pkcs7Configuration pkcs7 = new Pkcs7Configuration(absoluteKeyFile);

        decryption.setPkcs7(pkcs7);

        assertSame(pkcs7, decryption.getPkcs7());
    }

    @Test
    void createsPkcs7ConfigurationWithAbsoluteKeyFile() {
        String absoluteKeyFile =
                tempDir.resolve("private-key.pem").toAbsolutePath().toString();

        Pkcs7Configuration configuration = new Pkcs7Configuration("  " + absoluteKeyFile + "  ");

        assertEquals(absoluteKeyFile, configuration.getKeyFile());
        assertEquals(absoluteKeyFile, configuration.keyFile());
    }

    @Test
    void rejectsNullPkcs7KeyFile() {
        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> new ConfigurationContext.Pkcs7Configuration(null));

        assertThat(exception.getMessage(), containsString("non-empty file path"));
    }

    @Test
    void rejectsBlankPkcs7KeyFile() {
        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> new ConfigurationContext.Pkcs7Configuration("   "));

        assertThat(exception.getMessage(), containsString("non-empty file path"));
    }

    @Test
    void rejectsRelativePkcs7KeyFile() {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class, () -> new ConfigurationContext.Pkcs7Configuration("private-key.pem"));

        assertThat(exception.getMessage(), containsString("absolute path"));
    }

    @Test
    void skipsUnsupportedRecipientTypeAndDecryptsUsingRsaRecipient() throws Exception {
        byte[] kek = new byte[16];
        new SecureRandom().nextBytes(kek);

        CMSEnvelopedDataGenerator generator = new CMSEnvelopedDataGenerator();

        generator.addRecipientInfoGenerator(
                new JceKEKRecipientInfoGenerator(new byte[] {1}, new SecretKeySpec(kek, "AES")));

        generator.addRecipientInfoGenerator(new JceKeyTransRecipientInfoGenerator(new byte[] {2}, keyPair.getPublic()));

        CMSEnvelopedData envelopedData = generator.generate(
                new CMSProcessableByteArray(SECRET.getBytes(UTF_8)),
                new JceCMSContentEncryptorBuilder(AES256_CBC).build());

        String encrypted = getEncoder().encodeToString(envelopedData.getEncoded());

        String decrypted = engine.decrypt(encrypted, null);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void skipsUnsupportedKeyEncryptionAlgorithmAndDecryptsUsingRsaRecipient() throws Exception {
        String encrypted = encryptCmsWithUnsupportedKeyEncryptionAlgorithm(
                SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        String decrypted = engine.decrypt(encrypted, null);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void failsWhenAllRecipientsUseUnsupportedKeyEncryptionAlgorithms() throws Exception {
        String encrypted = encryptCmsWithUnsupportedKeyEncryptionAlgorithm(SECRET.getBytes(UTF_8), AES256_CBC);

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("No configured RSA private key"));
    }

    private static String encryptCmsWithUnsupportedKeyEncryptionAlgorithm(
            byte[] plaintext, ASN1ObjectIdentifier encryptionAlgorithm, PublicKey... validRecipientPublicKeys)
            throws Exception {

        CMSEnvelopedDataGenerator generator = new CMSEnvelopedDataGenerator();

        AlgorithmIdentifier unsupportedAlgorithm =
                new AlgorithmIdentifier(new ASN1ObjectIdentifier("1.2.3.4.5"), DERNull.INSTANCE);

        generator.addRecipientInfoGenerator(
                new KeyTransRecipientInfoGenerator(new byte[] {1}, new AsymmetricKeyWrapper(unsupportedAlgorithm) {
                    @Override
                    public byte[] generateWrappedKey(GenericKey encryptionKey) {
                        return new byte[] {1, 2, 3, 4};
                    }
                }) {});

        int recipientIndex = 2;
        for (PublicKey recipientPublicKey : validRecipientPublicKeys) {
            generator.addRecipientInfoGenerator(
                    new JceKeyTransRecipientInfoGenerator(new byte[] {(byte) recipientIndex++}, recipientPublicKey));
        }

        CMSEnvelopedData envelopedData = generator.generate(
                new CMSProcessableByteArray(plaintext), new JceCMSContentEncryptorBuilder(encryptionAlgorithm).build());

        return getEncoder().encodeToString(envelopedData.getEncoded());
    }

    @Test
    void rejectsPrivateKeyFileExceedingMaximumSize() throws Exception {
        byte[] oversizedKeyFile = new byte[65537];
        writeString(keyFile, new String(oversizedKeyFile, UTF_8));

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("Failed to load the decryption key file."));
        assertThat(exception.getMessage(), containsString("private key file exceeds the maximum allowed size"));
    }

    @Test
    void reusesCachedPrivateKeysWhenKeyFileIsUnchanged() throws Exception {
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        String firstDecryption = engine.decrypt(encrypted, null);
        String secondDecryption = engine.decrypt(encrypted, null);

        assertThat(firstDecryption, equalTo(SECRET));
        assertThat(secondDecryption, equalTo(SECRET));
    }

    @Test
    void decryptsWhenPrivateKeyFileContainsUtf8Bom() throws Exception {
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        String keyPem = readString(keyFile, UTF_8);
        writeString(keyFile, "\uFEFF" + keyPem, UTF_8);

        String decrypted = engine.decrypt(encrypted, null);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void usesEnvironmentVariableWhenSystemPropertyIsNotSet() throws Exception {
        clearProperty(KEY_PROP);
        environmentVariables.set(KEY_ENV, keyFile.toAbsolutePath().toString());

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        String decrypted = engine.decrypt(encrypted, null);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void usesEnvironmentVariableWhenSystemPropertyIsBlank() throws Exception {
        System.setProperty(KEY_PROP, " ");
        environmentVariables.set(KEY_ENV, keyFile.toAbsolutePath().toString());

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        String decrypted = engine.decrypt(encrypted, null);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void rejectsPaddingOnlyBase64Payload() {
        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt("====", null));

        assertThat(exception.getMessage(), containsString("Base64"));
    }

    @Test
    void usesYamlConfigurationWhenSystemPropertyAndEnvironmentVariableAreNotSet() throws Exception {
        clearProperty(KEY_PROP);
        environmentVariables.set(KEY_ENV, " ");

        ConfigurationContext context = new ConfigurationContext(null);
        DecryptionConfiguration decryption = context.getDecryption();

        decryption.setPkcs7(new Pkcs7Configuration(keyFile.toAbsolutePath().toString()));

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        String decrypted = engine.decrypt(encrypted, context);

        assertThat(decrypted, equalTo(SECRET));
    }

    @Test
    void rejectsMissingPrivateKeyConfiguration() throws Exception {
        clearProperty(KEY_PROP);
        environmentVariables.set(KEY_ENV, " ");

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("not configured"));
        assertThat(exception.getMessage(), containsString(KEY_PROP));
        assertThat(exception.getMessage(), containsString(KEY_ENV));
    }

    @Test
    void warnsWhenSystemPropertyOverridesYamlConfiguration() throws Exception {
        String yamlKeyPath =
                tempDir.resolve("yaml-private-key.pem").toAbsolutePath().toString();

        ConfigurationContext context = new ConfigurationContext(null);
        context.getDecryption().setPkcs7(new Pkcs7Configuration(yamlKeyPath));

        List<String> warnings = new ArrayList<>();
        context.addListener((node, message) -> warnings.add(message));

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        String decrypted = engine.decrypt(encrypted, context);

        assertThat(decrypted, equalTo(SECRET));
        assertEquals(1, warnings.size());
        assertThat(warnings.get(0), containsString(KEY_PROP));
        assertThat(warnings.get(0), containsString("overrides YAML"));
    }

    @Test
    void rejectsRelativePrivateKeyFilePath() throws Exception {
        System.setProperty(KEY_PROP, "private-key.pem");
        environmentVariables.set(KEY_ENV, " ");

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("must be absolute"));
    }

    @Test
    void rejectsRelativePrivateKeyFilePathFromEnvironmentVariable() throws Exception {
        clearProperty(KEY_PROP);
        environmentVariables.set(KEY_ENV, "private-key.pem");

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("must be absolute"));
    }

    @Test
    void rejectsIncompletePkcs8PemBlock() throws Exception {
        writeString(keyFile, "-----BEGIN PRIVATE KEY-----\n");

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("Failed to load configured PKCS#8 RSA private keys"));
    }

    @Test
    void rejectsRsaPrivateKeySmallerThan2048Bits() throws Exception {
        KeyPair weakKeyPair = generateKeyPair(1024);
        writePrivateKeys(keyFile, weakKeyPair.getPrivate());

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("RSA private keys must be at least 2048 bits"));
        assertSame(IllegalArgumentException.class, exception.getCause().getClass());
    }

    @Test
    void rejectsEmptyPrivateKeyFile() throws Exception {
        writeString(keyFile, "");

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("Failed to load configured PKCS#8 RSA private keys"));
    }

    @Test
    void rejectsCmsPayloadWithOnlyUnsupportedRecipientType() throws Exception {
        byte[] kek = new byte[16];
        new SecureRandom().nextBytes(kek);

        CMSEnvelopedDataGenerator generator = new CMSEnvelopedDataGenerator();

        generator.addRecipientInfoGenerator(
                new JceKEKRecipientInfoGenerator(new byte[] {1}, new SecretKeySpec(kek, "AES")));

        CMSEnvelopedData envelopedData = generator.generate(
                new CMSProcessableByteArray(SECRET.getBytes(UTF_8)),
                new JceCMSContentEncryptorBuilder(AES256_CBC).build());

        String encrypted = getEncoder().encodeToString(envelopedData.getEncoded());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("No configured RSA private key"));
    }

    @Test
    void rejectsNonRsaPrivateKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ecKeyPair = generator.generateKeyPair();
        writePrivateKeys(keyFile, ecKeyPair.getPrivate());

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("Failed to load configured PKCS#8 RSA private keys"));
        assertThat(exception.getCause(), notNullValue());
    }

    @Test
    void rejectsAes192ContentKeyDeclaredAsAes256() throws Exception {
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES192_CBC, keyPair.getPublic());

        String relabeled = relabelContentEncryptionAlgorithm(encrypted, AES256_CBC);

        assertThrows(GeneralSecurityException.class, () -> engine.decrypt(relabeled, null));
    }

    @Test
    void rejectsAes256ContentKeyDeclaredAsAes128() throws Exception {
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        String relabeled = relabelContentEncryptionAlgorithm(encrypted, CMSAlgorithm.AES128_CBC);

        assertThrows(GeneralSecurityException.class, () -> engine.decrypt(relabeled, null));
    }

    @Test
    void rejectsPkcs1RsaPrivateKeyWithPkcs8ConversionHint() throws Exception {
        writeString(keyFile, "-----BEGIN RSA PRIVATE KEY-----\ninvalid-key-data\n-----END RSA PRIVATE KEY-----\n");

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(exception.getMessage(), containsString("PKCS#1"));
        assertThat(exception.getMessage(), containsString("Convert the key to unencrypted PKCS#8 format"));
        assertSame(IllegalArgumentException.class, exception.getCause().getClass());
    }

    @Test
    void decryptsWithNullConfigurationContext() throws Exception {
        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        assertThat(engine.decrypt(encrypted, null), equalTo(SECRET));
    }

    @Test
    void decryptsWhenPkcs7ConfigurationIsNotSet() throws Exception {
        clearProperty(KEY_PROP);
        environmentVariables.set(KEY_ENV, keyFile.toAbsolutePath().toString());

        ConfigurationContext context = new ConfigurationContext(null);

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        assertThat(engine.decrypt(encrypted, context), equalTo(SECRET));
    }

    @Test
    void decryptsRsaPkcs1V15KeyTransportOutsideFipsMode() throws Exception {
        assertThat(decryptOpenSslFixture("aes128-rsa-v15.der"), equalTo(openSslFixturePlaintext()));
    }

    @Test
    void rejectsRsaPssPrivateKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSASSA-PSS");
        generator.initialize(2048);
        KeyPair rsaPssKeyPair = generator.generateKeyPair();

        writePrivateKeys(keyFile, rsaPssKeyPair.getPrivate());

        String encrypted = encryptCms(SECRET.getBytes(UTF_8), AES256_CBC, keyPair.getPublic());

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(encrypted, null));

        assertThat(
                exception.getMessage(),
                containsString("Invalid or unsupported private key. Only unencrypted PKCS#8 RSA keys are supported."));
    }

    private static String relabelContentEncryptionAlgorithm(String encrypted, ASN1ObjectIdentifier targetAlgorithm)
            throws Exception {

        byte[] cmsBytes = getDecoder().decode(encrypted);
        ContentInfo contentInfo = ContentInfo.getInstance(ASN1Primitive.fromByteArray(cmsBytes));
        EnvelopedData envelopedData = EnvelopedData.getInstance(contentInfo.getContent());

        EncryptedContentInfo replacementContentInfo =
                relabelEncryptedContentInfo(envelopedData.getEncryptedContentInfo(), targetAlgorithm);

        EnvelopedData replacementEnvelopedData = new EnvelopedData(
                envelopedData.getOriginatorInfo(),
                envelopedData.getRecipientInfos(),
                replacementContentInfo,
                envelopedData.getUnprotectedAttrs());

        ContentInfo replacementContent = new ContentInfo(contentInfo.getContentType(), replacementEnvelopedData);
        return getEncoder().encodeToString(replacementContent.getEncoded("DER"));
    }

    private static EncryptedContentInfo relabelEncryptedContentInfo(
            EncryptedContentInfo encryptedContentInfo, ASN1ObjectIdentifier targetAlgorithm) {

        AlgorithmIdentifier replacementAlgorithm = new AlgorithmIdentifier(
                targetAlgorithm,
                encryptedContentInfo.getContentEncryptionAlgorithm().getParameters());

        return new EncryptedContentInfo(
                encryptedContentInfo.getContentType(),
                replacementAlgorithm,
                encryptedContentInfo.getEncryptedContent());
    }

    private String decryptOpenSslFixture(String fixtureName) throws Exception {
        Path openSslKeyFile = tempDir.resolve("openssl-rsa-key-pkcs8.pem");
        write(openSslKeyFile, openSslFixtureBytes("openssl-rsa-key-pkcs8.pem"));
        System.setProperty(KEY_PROP, openSslKeyFile.toAbsolutePath().toString());

        String encrypted = getEncoder().encodeToString(openSslFixtureBytes(fixtureName));
        return engine.decrypt(encrypted, null);
    }

    private static String openSslFixturePlaintext() throws IOException {
        return new String(openSslFixtureBytes("plaintext.txt"), UTF_8);
    }

    private static byte[] openSslFixtureBytes(String resourceName) throws IOException {
        try (var stream = Pkcs7EncryptionEngineTest.class.getResourceAsStream("/pkcs7-openssl/" + resourceName)) {
            return Objects.requireNonNull(stream, resourceName).readAllBytes();
        }
    }

    private static KeyPair generateKeyPair() throws GeneralSecurityException {
        return generateKeyPair(2048);
    }

    private static KeyPair generateKeyPair(int keySize) throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(keySize);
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
