package io.jenkins.plugins.casc;

import static com.nimbusds.jose.CompressionAlgorithm.DEF;
import static com.nimbusds.jose.EncryptionMethod.A128GCM;
import static com.nimbusds.jose.EncryptionMethod.A256GCM;
import static com.nimbusds.jose.JWEAlgorithm.RSA_OAEP_256;
import static com.nimbusds.jose.JWEAlgorithm.RSA_OAEP_384;
import static io.jenkins.plugins.casc.impl.JweEncryptionEngine.KEY_ENV;
import static io.jenkins.plugins.casc.impl.JweEncryptionEngine.KEY_PROP;
import static java.lang.String.format;
import static java.lang.System.clearProperty;
import static java.lang.System.getProperty;
import static java.lang.System.setProperty;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.createTempDirectory;
import static java.nio.file.Files.createTempFile;
import static java.nio.file.Files.deleteIfExists;
import static java.nio.file.Files.exists;
import static java.nio.file.Files.isReadable;
import static java.nio.file.Files.readString;
import static java.nio.file.Files.write;
import static java.nio.file.Files.writeString;
import static java.nio.file.StandardOpenOption.APPEND;
import static java.util.Arrays.fill;
import static java.util.Base64.getDecoder;
import static java.util.Base64.getMimeEncoder;
import static java.util.Base64.getUrlEncoder;
import static java.util.Objects.requireNonNull;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.JWEObjectJSON;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.UnprotectedHeader;
import com.nimbusds.jose.crypto.RSAEncrypter;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.util.Base64;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jose.util.JSONObjectUtils;
import io.jenkins.plugins.casc.impl.JweEncryptionEngine;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPrivateKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;

@ExtendWith(SystemStubsExtension.class)
class JweEncryptionEngineTest {

    @SystemStub
    private EnvironmentVariables environmentVariables = new EnvironmentVariables();

    private JweEncryptionEngine engine;
    private KeyPair keyPair;
    private Path keyFile;
    private String originalKeyProperty;

    @BeforeEach
    void setUp() throws Exception {
        originalKeyProperty = getProperty(KEY_PROP);

        keyPair = generateKeyPair(2048);
        keyFile = createTempFile("casc-rsa-key", ".pem");
        writePrivateKey(keyFile, keyPair.getPrivate());

        setProperty(KEY_PROP, keyFile.toAbsolutePath().toString());

        engine = new JweEncryptionEngine();
    }

    @AfterEach
    void tearDown() throws IOException {
        if (originalKeyProperty == null) {
            clearProperty(KEY_PROP);
        } else {
            setProperty(KEY_PROP, originalKeyProperty);
        }

        if (keyFile != null) {
            deleteIfExists(keyFile);
        }
    }

    @Test
    void rejectsMissingKidInHeader() throws Exception {
        JWEHeader header = new JWEHeader.Builder(RSA_OAEP_256, A256GCM).build();
        JWEObject jwe = new JWEObject(header, new Payload("secret"));
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        String ciphertext = jwe.serialize();

        assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));
    }

    @Test
    void decryptsValidOaepSha256PayloadWithMatchingKid() throws Exception {
        String secret = "my-test-password";
        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt(secret, keyPair.getPublic(), kid);

        assertEquals(secret, engine.decrypt(ciphertext, null));
    }

    @Test
    void failsWhenKidDoesNotMatchLocalKeys() throws Exception {
        String ciphertext = encrypt("my-test-password", keyPair.getPublic(), "non-existent-kid");

        assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));
    }

    @Test
    void decryptsMultipleKeysInSinglePemFileAfterFileChanges() throws Exception {
        KeyPair newKeyPair = generateKeyPair(2048);
        String newKid = computeKeyId(newKeyPair.getPrivate());

        String secretOldKey = "old-secret";
        String ciphertextOld = encrypt(secretOldKey, keyPair.getPublic(), computeKeyId(keyPair.getPrivate()));

        assertEquals(secretOldKey, engine.decrypt(ciphertextOld, null));

        writeString(keyFile, formatPrivateKeyPem(newKeyPair.getPrivate()), UTF_8, APPEND);

        String secretNewKey = "new-secret";
        String ciphertextNew = encrypt(secretNewKey, newKeyPair.getPublic(), newKid);

        assertEquals(secretOldKey, engine.decrypt(ciphertextOld, null));
        assertEquals(secretNewKey, engine.decrypt(ciphertextNew, null));
    }

    @Test
    void stopsUsingRemovedKeysAfterFileChanges() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("my-test-password", keyPair.getPublic(), kid);

        assertEquals("my-test-password", engine.decrypt(ciphertext, null));

        writeString(keyFile, "", UTF_8);

        assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));
    }

    @Test
    void doesNotUseCachedKeysWhenReplacementFileIsInvalid() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("my-test-password", keyPair.getPublic(), kid);

        assertEquals("my-test-password", engine.decrypt(ciphertext, null));

        writeString(keyFile, "invalid PEM content", UTF_8);

        assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));
    }

    @Test
    void failsWhenCiphertextWasEncryptedWithAnotherKey() throws Exception {
        KeyPair otherKeyPair = generateKeyPair(2048);
        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("my-test-password", otherKeyPair.getPublic(), kid);

        assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));
    }

    @Test
    void rejectsInvalidJwePayload() {
        assertThrows(IllegalArgumentException.class, () -> engine.decrypt("not.a.valid.jwe.format", null));
    }

    @Test
    void failsWhenKeyConfigurationIsMissing() throws Exception {
        setProperty(KEY_PROP, "");
        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> new JweEncryptionEngine().decrypt(ciphertext, null));

        assertTrue(exception.getMessage().contains("not configured"));
    }

    @Test
    void acceptsRelativeSystemPropertyKeyFilePath() throws Exception {
        Path relativeKeyPath = Path.of("").toAbsolutePath().relativize(keyFile.toAbsolutePath());
        assumeTrue(!relativeKeyPath.isAbsolute());

        setProperty(KEY_PROP, relativeKeyPath.toString());

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("relative-path-secret", keyPair.getPublic(), kid);

        assertEquals("relative-path-secret", engine.decrypt(ciphertext, null));
    }

    @Test
    void acceptsRelativeEnvironmentVariableKeyFilePath() throws Exception {
        clearProperty(KEY_PROP);
        Path relativeKeyPath = Path.of("").toAbsolutePath().relativize(keyFile.toAbsolutePath());
        assumeTrue(!relativeKeyPath.isAbsolute());
        environmentVariables.set(KEY_ENV, relativeKeyPath.toString());

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("relative-path-secret", keyPair.getPublic(), kid);

        assertEquals("relative-path-secret", engine.decrypt(ciphertext, null));
    }

    @Test
    void failsWhenKeyFileDoesNotExist() throws Exception {
        setProperty(
                KEY_PROP,
                keyFile.resolveSibling("missing-private-key.pem")
                        .toAbsolutePath()
                        .toString());

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        assertThrows(IllegalStateException.class, () -> new JweEncryptionEngine().decrypt(ciphertext, null));
    }

    @Test
    void rejectsMalformedPemKey() throws Exception {
        writeString(keyFile, "this is not a PEM private key", UTF_8);

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        assertThrows(IllegalStateException.class, () -> new JweEncryptionEngine().decrypt(ciphertext, null));
    }

    @Test
    void rejectsRsaKeySmallerThan2048Bits() throws Exception {
        KeyPair weakKeyPair = generateKeyPair(1024);
        writePrivateKey(keyFile, weakKeyPair.getPrivate());

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        assertThrows(IllegalStateException.class, () -> new JweEncryptionEngine().decrypt(ciphertext, null));
    }

    @Test
    void rejectsOversizedKeyFile() throws Exception {
        write(keyFile, new byte[64 * 1024 + 1]);

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> new JweEncryptionEngine().decrypt(ciphertext, null));
        assertTrue(exception.getMessage().startsWith("Failed to load the decryption key file."));
        assertTrue(exception.getMessage().contains("maximum allowed size"));
    }

    @Test
    void rejectsInvalidUtf8KeyFileAsLoadingFailure() throws Exception {
        write(keyFile, new byte[] {(byte) 0xC3, 0x28});

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> new JweEncryptionEngine().decrypt(ciphertext, null));
        assertTrue(exception.getMessage().startsWith("Failed to load the decryption key file."));
        assertTrue(exception.getMessage().contains("not valid UTF-8"));
    }

    @Test
    void rejectsSpecialFileWithoutReadingUnboundedData() throws Exception {
        Path zeroFile = Path.of("/dev/zero");
        assumeTrue(exists(zeroFile) && isReadable(zeroFile));

        setProperty(KEY_PROP, zeroFile.toAbsolutePath().toString());

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        assertThrows(IllegalStateException.class, () -> new JweEncryptionEngine().decrypt(ciphertext, null));
    }

    @Test
    void rejectsDirectoryAsKeyFile() throws Exception {
        Path directory = createTempDirectory("casc-key-directory");

        try {
            setProperty(KEY_PROP, directory.toString());

            String kid = computeKeyId(keyPair.getPrivate());
            String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

            IllegalStateException exception = assertThrows(
                    IllegalStateException.class, () -> new JweEncryptionEngine().decrypt(ciphertext, null));

            assertTrue(exception.getMessage().contains("regular file"));
            assertTrue(
                    exception.getMessage().contains(directory.toAbsolutePath().toString()));
        } finally {
            deleteIfExists(directory);
        }
    }

    @Test
    void decryptsExternalJweFixtureSuccessfully() throws Exception {
        KeyPair externalKeyPair = generateKeyPair(2048);

        String pemKey = formatPrivateKeyPem(externalKeyPair.getPrivate());
        writeString(keyFile, pemKey, UTF_8);

        String kid = computeKeyId(externalKeyPair.getPrivate());
        String externalJwe = encrypt("openssl-interop-secret", externalKeyPair.getPublic(), kid);

        assertEquals("openssl-interop-secret", engine.decrypt(externalJwe, null));
    }

    @Test
    void decryptsNodeJoseInteropFixtureSuccessfully() throws Exception {
        String fixture = readString(
                        Paths.get(requireNonNull(getClass().getResource("node-jose-interop-secret.jwe"))
                                .toURI()),
                        UTF_8)
                .trim();

        String[] segments = fixture.split("\\.");
        assertEquals(5, segments.length, "JWE compact serialization must contain exactly 5 segments");

        JWEObject jweObject = JWEObject.parse(fixture);
        JWEHeader header = jweObject.getHeader();
        assertEquals(RSA_OAEP_256, header.getAlgorithm());
        assertEquals(A256GCM, header.getEncryptionMethod());
        assertEquals("-C_Vr8I_0MI", header.getKeyID());

        String secretKeyPem = readString(
                Paths.get(requireNonNull(getClass().getResource("secret.key")).toURI()), UTF_8);
        PrivateKey privateKey = parsePrivateKey(secretKeyPem);
        assertEquals(header.getKeyID(), computeKeyId(privateKey));

        writePrivateKey(keyFile, privateKey);

        assertEquals("node-jose-interop-secret", engine.decrypt(fixture, null));
    }

    @Test
    void failsWhenCompactJweAuthenticationFails() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("authentication-failure-secret", keyPair.getPublic(), kid);

        String[] parts = ciphertext.split("\\.");
        byte[] encryptedPayload = Base64URL.from(parts[3]).decode();
        encryptedPayload[0] ^= 0x01;
        parts[3] = Base64URL.encode(encryptedPayload).toString();

        String tamperedJwe = String.join(".", parts);

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(tamperedJwe, null));

        assertTrue(exception.getMessage().contains("JWE decryption failed"));
    }

    @Test
    void decryptsFlattenedJsonSerialization() throws Exception {
        String secret = "flattened-json-secret";
        String ciphertext = encryptJson(secret, keyPair.getPublic(), computeKeyId(keyPair.getPrivate()), false);

        assertTrue(ciphertext.startsWith("{"));
        assertEquals(secret, engine.decrypt(ciphertext, null));
    }

    @Test
    void failsWhenJsonJweAuthenticationFails() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encryptJson("authentication-failure-secret", keyPair.getPublic(), kid, false);

        JWEObjectJSON parsed = JWEObjectJSON.parse(ciphertext);
        byte[] encryptedPayload = parsed.getCipherText().decode();
        encryptedPayload[0] ^= 0x01;

        JWEObjectJSON tamperedJwe = new JWEObjectJSON(
                parsed.getHeader(),
                Base64URL.encode(encryptedPayload),
                parsed.getIV(),
                parsed.getAuthTag(),
                parsed.getRecipients(),
                parsed.getUnprotectedHeader(),
                null);

        GeneralSecurityException exception = assertThrows(
                GeneralSecurityException.class, () -> engine.decrypt(tamperedJwe.serializeFlattened(), null));

        assertTrue(exception.getMessage().contains("JWE decryption failed"));
    }

    @Test
    void decryptsGeneralJsonSerializationWithSingleRecipient() throws Exception {
        String secret = "general-json-secret";
        String ciphertext = encryptJson(secret, keyPair.getPublic(), computeKeyId(keyPair.getPrivate()), true);

        assertTrue(ciphertext.contains("\"recipients\""));
        assertEquals(secret, engine.decrypt(ciphertext, null));
    }

    @Test
    void rejectsGeneralJsonSerializationWithMultipleRecipients() throws Exception {
        String compact = encrypt("multiple-recipients-secret", keyPair.getPublic(), computeKeyId(keyPair.getPrivate()));
        JWEObjectJSON singleRecipient = new JWEObjectJSON(JWEObject.parse(compact));
        List<JWEObjectJSON.Recipient> recipients = new ArrayList<>(singleRecipient.getRecipients());
        recipients.add(recipients.get(0));

        JWEObjectJSON multipleRecipients = new JWEObjectJSON(
                singleRecipient.getHeader(),
                singleRecipient.getCipherText(),
                singleRecipient.getIV(),
                singleRecipient.getAuthTag(),
                recipients,
                singleRecipient.getUnprotectedHeader(),
                null);

        assertThrows(GeneralSecurityException.class, () -> engine.decrypt(multipleRecipients.serializeGeneral(), null));
    }

    @Test
    void decryptsJsonSerializationWithSharedUnprotectedHeader() throws Exception {
        String secret = "shared-unprotected-header-secret";
        JWEHeader protectedHeader = new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                .keyID(computeKeyId(keyPair.getPrivate()))
                .build();
        JWEObjectJSON jwe = new JWEObjectJSON(
                protectedHeader,
                new Payload(secret),
                new UnprotectedHeader.Builder().param("typ", "JWE").build(),
                null);
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        assertEquals(secret, engine.decrypt(jwe.serializeFlattened(), null));
    }

    @Test
    void decryptsGeneralJsonSerializationWithRecipientUnprotectedHeader() throws Exception {
        String secret = "recipient-unprotected-header-secret";
        String compact = encrypt(secret, keyPair.getPublic(), computeKeyId(keyPair.getPrivate()));
        JWEObjectJSON parsed = new JWEObjectJSON(JWEObject.parse(compact));
        JWEObjectJSON.Recipient originalRecipient = parsed.getRecipients().get(0);
        List<JWEObjectJSON.Recipient> recipients = List.of(new JWEObjectJSON.Recipient(
                new UnprotectedHeader.Builder().param("cty", "text/plain").build(),
                originalRecipient.getEncryptedKey()));
        JWEObjectJSON withRecipientHeader = new JWEObjectJSON(
                parsed.getHeader(),
                parsed.getCipherText(),
                parsed.getIV(),
                parsed.getAuthTag(),
                recipients,
                parsed.getUnprotectedHeader(),
                null);

        assertEquals(secret, engine.decrypt(withRecipientHeader.serializeGeneral(), null));
    }

    @Test
    void rejectsDuplicateProtectedAndSharedUnprotectedHeaderParameters() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String compact = encrypt("duplicate-header-secret", keyPair.getPublic(), kid);
        JWEObjectJSON parsed = new JWEObjectJSON(JWEObject.parse(compact));
        JWEObjectJSON jwe = new JWEObjectJSON(
                parsed.getHeader(),
                parsed.getCipherText(),
                parsed.getIV(),
                parsed.getAuthTag(),
                parsed.getRecipients(),
                new UnprotectedHeader.Builder().keyID(kid).build(),
                null);
        String serialized = jwe.serializeFlattened();

        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt(serialized, null));

        assertThat(exception.getMessage(), containsString("Failed to parse JWE payload"));
    }

    @Test
    void rejectsUnsupportedSharedUnprotectedHeaderParameters() throws Exception {
        JWEHeader protectedHeader = new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                .keyID(computeKeyId(keyPair.getPrivate()))
                .build();
        JWEObjectJSON jwe = new JWEObjectJSON(
                protectedHeader,
                new Payload("unsupported-unprotected-header-secret"),
                new UnprotectedHeader.Builder().param("custom", "value").build(),
                null);
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        assertThrows(GeneralSecurityException.class, () -> engine.decrypt(jwe.serializeFlattened(), null));
    }

    @Test
    void decryptsJsonSerializationWithExternalAuthenticatedData() throws Exception {
        String secret = "json-aad-secret";
        String kid = computeKeyId(keyPair.getPrivate());
        JWEHeader protectedHeader =
                new JWEHeader.Builder(RSA_OAEP_256, A256GCM).keyID(kid).build();
        byte[] aad = "external-json-aad".getBytes(UTF_8);
        JWEObjectJSON jwe = new JWEObjectJSON(protectedHeader, new Payload(secret), null, aad);
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        assertEquals(secret, engine.decrypt(jwe.serializeFlattened(), null));
    }

    @Test
    void rejectsKidOnlyPresentInSharedUnprotectedHeader() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        JWEHeader protectedHeader = new JWEHeader.Builder(RSA_OAEP_256, A256GCM).build();
        JWEObjectJSON jwe = new JWEObjectJSON(
                protectedHeader,
                new Payload("unprotected-kid-secret"),
                new UnprotectedHeader.Builder().keyID(kid).build(),
                null);
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(jwe.serializeFlattened(), null));

        assertEquals("JWE header must contain alg, enc, and kid.", exception.getMessage());
    }

    @Test
    void acceptsWhitespaceInJsonSerialization() throws Exception {
        String secret = "pretty-json-secret";
        String ciphertext = encryptJson(secret, keyPair.getPublic(), computeKeyId(keyPair.getPrivate()), true);
        String prettyJson =
                ciphertext.replace(",", ",\n  ").replace("{", "{\n  ").replace("}", "\n}");

        assertEquals(secret, engine.decrypt(prettyJson, null));
    }

    @Test
    void rejectsMalformedJsonSerialization() {
        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt("{not-valid-json}", null));

        assertTrue(exception.getMessage().contains("Failed to parse JWE payload"));
    }

    @Test
    void rejectsOversizedJwePayload() {
        int maxJweSize = 10 * 1024 * 1024;

        char[] oversizedChars = new char[maxJweSize + 1];
        fill(oversizedChars, 'a');

        String oversizedJwe = new String(oversizedChars);

        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt(oversizedJwe, null));

        assertEquals("JWE payload exceeds the maximum allowed size.", exception.getMessage());
    }

    @Test
    void rejectsDecryptedPayloadThatIsNotValidUtf8() throws Exception {
        byte[] invalidUtf8 = {(byte) 0xC3, (byte) 0x28};

        String kid = computeKeyId(keyPair.getPrivate());

        JWEHeader header =
                new JWEHeader.Builder(RSA_OAEP_256, A256GCM).keyID(kid).build();

        JWEObject jwe = new JWEObject(header, new Payload(invalidUtf8));
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        String ciphertext = jwe.serialize();

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));

        assertEquals("Decrypted JWE payload is not valid UTF-8.", exception.getMessage());

        assertInstanceOf(CharacterCodingException.class, exception.getCause());
    }

    @Test
    void rejectsUnsupportedKeyManagementAlgorithm() throws Exception {
        JWEHeader header = new JWEHeader.Builder(RSA_OAEP_384, A256GCM)
                .keyID(computeKeyId(keyPair.getPrivate()))
                .build();

        JWEObject jwe = new JWEObject(header, new Payload("secret"));
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        String ciphertext = jwe.serialize();

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));

        assertEquals("Unsupported JWE key management algorithm. Expected RSA-OAEP-256.", exception.getMessage());
    }

    @Test
    void rejectsUnsupportedContentEncryptionAlgorithm() throws Exception {
        JWEHeader header = new JWEHeader.Builder(RSA_OAEP_256, A128GCM)
                .keyID(computeKeyId(keyPair.getPrivate()))
                .build();

        JWEObject jwe = new JWEObject(header, new Payload("secret"));
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        String ciphertext = jwe.serialize();

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));

        assertEquals("Unsupported JWE content encryption algorithm. Expected A256GCM.", exception.getMessage());
    }

    @Test
    void rejectsJweCompression() throws Exception {
        JWEHeader header = new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                .keyID(computeKeyId(keyPair.getPrivate()))
                .compressionAlgorithm(DEF)
                .build();

        JWEObject jwe = new JWEObject(header, new Payload("secret"));
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        String ciphertext = jwe.serialize();

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));

        assertEquals("JWE compression is not supported.", exception.getMessage());
    }

    @Test
    void rejectsCriticalJweHeaders() throws Exception {
        JWEHeader header = new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                .keyID(computeKeyId(keyPair.getPrivate()))
                .criticalParams(Set.of("test"))
                .customParam("test", "value")
                .build();

        JWEObject jwe = new JWEObject(header, new Payload("secret"));
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        String ciphertext = jwe.serialize();

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));

        assertEquals("Critical JWE headers are not supported.", exception.getMessage());
    }

    @Test
    void rejectsBlankKidInHeader() throws Exception {
        JWEHeader header =
                new JWEHeader.Builder(RSA_OAEP_256, A256GCM).keyID(" ").build();

        JWEObject jwe = new JWEObject(header, new Payload("secret"));
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        String ciphertext = jwe.serialize();

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));

        assertEquals("JWE protected header must contain a key ID (kid).", exception.getMessage());
    }

    @Test
    void rejectsUnreadableKeyFile() throws Exception {
        Path unreadableFile = createTempFile("casc-unreadable-key", ".pem");

        try {
            writePrivateKey(unreadableFile, keyPair.getPrivate());

            boolean permissionsChanged = unreadableFile.toFile().setReadable(false, false);

            assumeTrue(permissionsChanged && !isReadable(unreadableFile));

            setProperty(KEY_PROP, unreadableFile.toAbsolutePath().toString());

            String kid = computeKeyId(keyPair.getPrivate());
            String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

            IllegalStateException exception =
                    assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));

            assertTrue(exception.getMessage().contains("not readable"));
            assertTrue(exception
                    .getMessage()
                    .contains(unreadableFile.toAbsolutePath().toString()));
        } finally {
            if (!unreadableFile.toFile().setReadable(true, true)) {
                unreadableFile.toFile().deleteOnExit();
            }
            deleteIfExists(unreadableFile);
        }
    }

    @Test
    void rejectsPemWithMalformedBeginMarker() throws Exception {
        writeString(keyFile, "-----BEGIN PRIVATE KEY", UTF_8);

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));

        assertTrue(
                exception
                        .getMessage()
                        .startsWith(
                                "Failed to parse the PKCS#8 RSA private keys. Ensure they are valid, unencrypted PKCS#8 PEM blocks."),
                "Message should start with base error");

        assertInstanceOf(IllegalArgumentException.class, exception.getCause());

        assertEquals(
                "Malformed PEM block: missing end of BEGIN marker.",
                exception.getCause().getMessage());
    }

    @Test
    void rejectsTraditionalPkcs1RsaPrivateKey() throws Exception {
        writeString(keyFile, """
                -----BEGIN RSA PRIVATE KEY-----
                invalid-key-data
                -----END RSA PRIVATE KEY-----
                """, UTF_8);

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));

        assertTrue(
                exception
                        .getMessage()
                        .startsWith(
                                "Failed to parse the PKCS#8 RSA private keys. Ensure they are valid, unencrypted PKCS#8 PEM blocks."),
                "Message should start with base error");

        assertInstanceOf(IllegalArgumentException.class, exception.getCause());

        assertEquals(
                "Traditional PKCS#1 RSA keys are not supported. Please convert to PKCS#8 format.",
                exception.getCause().getMessage());
    }

    @Test
    void rejectsUnsupportedPemBlockType() throws Exception {
        writeString(keyFile, """
                -----BEGIN ENCRYPTED PRIVATE KEY-----
                invalid-key-data
                -----END ENCRYPTED PRIVATE KEY-----
                """, UTF_8);

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));

        assertTrue(
                exception
                        .getMessage()
                        .startsWith(
                                "Failed to parse the PKCS#8 RSA private keys. Ensure they are valid, unencrypted PKCS#8 PEM blocks."),
                "Message should start with base error");

        assertInstanceOf(IllegalArgumentException.class, exception.getCause());

        assertEquals(
                "Unexpected PEM block type: ENCRYPTED PRIVATE KEY",
                exception.getCause().getMessage());
    }

    @Test
    void rejectsPemWithMissingEndMarker() throws Exception {
        writeString(keyFile, """
                -----BEGIN PRIVATE KEY-----
                some-base64-data
                """, UTF_8);

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));

        assertTrue(
                exception
                        .getMessage()
                        .startsWith(
                                "Failed to parse the PKCS#8 RSA private keys. Ensure they are valid, unencrypted PKCS#8 PEM blocks."),
                "Message should start with base error");

        assertInstanceOf(IllegalArgumentException.class, exception.getCause());

        assertEquals(
                "Incomplete PEM block missing end marker.", exception.getCause().getMessage());
    }

    @Test
    void rejectsNonCrtRsaPrivateKey() throws Exception {
        RSAPrivateCrtKey crtKey = (RSAPrivateCrtKey) keyPair.getPrivate();
        RSAPrivateKeySpec nonCrtSpec = new RSAPrivateKeySpec(crtKey.getModulus(), crtKey.getPrivateExponent());

        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        PrivateKey nonCrtKey = keyFactory.generatePrivate(nonCrtSpec);

        writePrivateKey(keyFile, nonCrtKey);

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));

        assertTrue(
                exception
                        .getMessage()
                        .startsWith(
                                "Failed to parse the PKCS#8 RSA private keys. Ensure they are valid, unencrypted PKCS#8 PEM blocks."),
                "Message should start with base error");

        assertInstanceOf(IllegalArgumentException.class, exception.getCause());

        assertEquals(
                "The provided PKCS#8 key is not an RSA CRT key.",
                exception.getCause().getMessage());
    }

    @Test
    void rejectsDuplicateRsaKeyIds() throws Exception {
        String pemKey = formatPrivateKeyPem(keyPair.getPrivate());

        writeString(keyFile, pemKey + pemKey, UTF_8);

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));

        assertTrue(
                exception
                        .getMessage()
                        .startsWith(
                                "Failed to parse the PKCS#8 RSA private keys. Ensure they are valid, unencrypted PKCS#8 PEM blocks."),
                "Message should start with base error");

        assertInstanceOf(IllegalArgumentException.class, exception.getCause());

        assertEquals("Duplicate RSA key ID found: " + kid, exception.getCause().getMessage());
    }

    @Test
    void decryptsJweWithTypHeader() throws Exception {
        String secret = "secret-with-typ";
        String kid = computeKeyId(keyPair.getPrivate());

        JWEHeader header = new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                .keyID(kid)
                .type(new JOSEObjectType("JWE"))
                .build();

        String ciphertext = encrypt(secret, keyPair.getPublic(), header);

        assertEquals(secret, engine.decrypt(ciphertext, null));
    }

    @Test
    void decryptsJweWithCtyHeader() throws Exception {
        String secret = "secret-with-cty";
        String kid = computeKeyId(keyPair.getPrivate());

        JWEHeader header = new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                .keyID(kid)
                .contentType("JWT")
                .build();

        String ciphertext = encrypt(secret, keyPair.getPublic(), header);

        assertEquals(secret, engine.decrypt(ciphertext, null));
    }

    @Test
    void decryptsJweWithTypAndCtyHeaders() throws Exception {
        String secret = "secret-with-typ-and-cty";
        String kid = computeKeyId(keyPair.getPrivate());

        JWEHeader header = new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                .keyID(kid)
                .type(new JOSEObjectType("JWE"))
                .contentType("JWT")
                .build();

        String ciphertext = encrypt(secret, keyPair.getPublic(), header);

        assertEquals(secret, engine.decrypt(ciphertext, null));
    }

    @Test
    void parsesKeyFileWithUtf8BomHeader() throws Exception {
        String pemKey = "\uFEFF" + formatPrivateKeyPem(keyPair.getPrivate());
        writeString(keyFile, pemKey, UTF_8);

        String secret = "secret-with-bom";
        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt(secret, keyPair.getPublic(), kid);

        assertEquals(secret, engine.decrypt(ciphertext, null));
    }

    @Test
    void rejectsArbitraryTextBeforePemBlock() throws Exception {
        String keyContent = "Bag Attributes\n    friendlyName: my-key\n" + formatPrivateKeyPem(keyPair.getPrivate());
        writeString(keyFile, keyContent, UTF_8);

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));

        assertTrue(
                exception.getMessage().contains("Unexpected or malformed content found outside of PEM blocks"),
                "Arbitrary text before PEM blocks must be explicitly rejected");
    }

    @Test
    void rejectsArbitraryTextBetweenPemBlocks() throws Exception {
        KeyPair keyPair2 = generateKeyPair(2048);
        String keyContent = formatPrivateKeyPem(keyPair.getPrivate())
                + "\n# Some metadata text between blocks\n"
                + formatPrivateKeyPem(keyPair2.getPrivate());
        writeString(keyFile, keyContent, UTF_8);

        String kid = computeKeyId(keyPair.getPrivate());
        String ciphertext = encrypt("secret", keyPair.getPublic(), kid);

        IllegalStateException exception =
                assertThrows(IllegalStateException.class, () -> engine.decrypt(ciphertext, null));

        assertTrue(
                exception.getMessage().contains("Unexpected or malformed content found outside of PEM blocks"),
                "Arbitrary text between PEM blocks must be explicitly rejected");
    }

    @Test
    void rejectsKidContainingInvalidCharacters() throws Exception {
        String invalidKid = "kid\u007F";

        JWEHeader header =
                new JWEHeader.Builder(RSA_OAEP_256, A256GCM).keyID(invalidKid).build();

        JWEObject jwe = new JWEObject(header, new Payload("secret"));
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

        String ciphertext = jwe.serialize();

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));

        assertEquals("JWE key ID contains invalid characters.", exception.getMessage());
    }

    @Test
    void rejectsDuplicateProtectedAndRecipientUnprotectedHeaderParameters() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());

        String compact = encrypt("duplicate-recipient-header-secret", keyPair.getPublic(), kid);
        JWEObjectJSON parsed = new JWEObjectJSON(JWEObject.parse(compact));

        JWEObjectJSON.Recipient originalRecipient = parsed.getRecipients().get(0);

        List<JWEObjectJSON.Recipient> recipients = List.of(new JWEObjectJSON.Recipient(
                new UnprotectedHeader.Builder().keyID(kid).build(), originalRecipient.getEncryptedKey()));

        JWEObjectJSON jwe = new JWEObjectJSON(
                parsed.getHeader(),
                parsed.getCipherText(),
                parsed.getIV(),
                parsed.getAuthTag(),
                recipients,
                parsed.getUnprotectedHeader(),
                null);

        String serialized = jwe.serializeGeneral();

        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt(serialized, null));

        assertThat(exception.getMessage(), containsString("Failed to parse JWE payload"));
    }

    @Test
    void rejectsMissingProtectedHeaderInJsonSerialization() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String compact = encrypt("missing-protected-header-secret", keyPair.getPublic(), kid);
        JWEObjectJSON parsed = new JWEObjectJSON(JWEObject.parse(compact));

        Map<String, Object> json = new HashMap<>(parsed.toFlattenedJSONObject());
        json.remove("protected");
        json.put("unprotected", Map.of("kid", kid));
        String serialized = JSONObjectUtils.toJSONString(json);

        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt(serialized, null));

        assertThat(exception.getMessage(), containsString("Failed to parse JWE payload"));
    }

    @Test
    void rejectsUnsupportedTopLevelHeaderInFlattenedJsonSerialization() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String compact = encrypt("flattened-unsupported-header-secret", keyPair.getPublic(), kid);
        JWEObjectJSON parsed = new JWEObjectJSON(JWEObject.parse(compact));

        Map<String, Object> json = new HashMap<>(parsed.toFlattenedJSONObject());
        json.put("header", Map.of("jku", "https://example.com/jwks.json"));
        String serialized = JSONObjectUtils.toJSONString(json);

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(serialized, null));

        assertEquals(
                "JWE unprotected header contains unsupported parameter 'jku'. "
                        + "Allowed parameters are alg, enc, kid, typ, and cty.",
                exception.getMessage());
    }

    @Test
    void rejectsDuplicateProtectedAndTopLevelHeaderInFlattenedJsonSerialization() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String compact = encrypt("flattened-duplicate-protected-header-secret", keyPair.getPublic(), kid);
        JWEObjectJSON parsed = new JWEObjectJSON(JWEObject.parse(compact));

        Map<String, Object> json = new HashMap<>(parsed.toFlattenedJSONObject());
        json.put("header", Map.of("kid", kid));
        String serialized = JSONObjectUtils.toJSONString(json);

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(serialized, null));

        assertEquals("JWE unprotected header contains conflicting parameter 'kid'.", exception.getMessage());
    }

    @Test
    void rejectsDuplicateSharedUnprotectedAndTopLevelHeaderInFlattenedJsonSerialization() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String compact = encrypt("flattened-duplicate-unprotected-header-secret", keyPair.getPublic(), kid);
        JWEObjectJSON parsed = new JWEObjectJSON(JWEObject.parse(compact));

        Map<String, Object> json = new HashMap<>(parsed.toFlattenedJSONObject());
        json.put("unprotected", Map.of("typ", "JWT"));
        json.put("header", Map.of("typ", "JWT"));
        String serialized = JSONObjectUtils.toJSONString(json);

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(serialized, null));

        assertEquals("JWE unprotected header contains conflicting parameter 'typ'.", exception.getMessage());
    }

    @Test
    void decryptsFlattenedJsonSerializationWithAllowedTopLevelHeader() throws Exception {
        String secret = "flattened-allowed-header-secret";
        String kid = computeKeyId(keyPair.getPrivate());
        String compact = encrypt(secret, keyPair.getPublic(), kid);
        JWEObjectJSON parsed = new JWEObjectJSON(JWEObject.parse(compact));

        Map<String, Object> json = new HashMap<>(parsed.toFlattenedJSONObject());
        json.put("header", Map.of("typ", "JWT"));
        String serialized = JSONObjectUtils.toJSONString(json);

        assertEquals(secret, engine.decrypt(serialized, null));
    }

    @Test
    void rejectsNonObjectTopLevelHeaderInFlattenedJsonSerialization() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String compact = encrypt("flattened-non-object-header-secret", keyPair.getPublic(), kid);
        JWEObjectJSON parsed = new JWEObjectJSON(JWEObject.parse(compact));

        Map<String, Object> json = new HashMap<>(parsed.toFlattenedJSONObject());
        json.put("header", "not-an-object");
        String serialized = JSONObjectUtils.toJSONString(json);

        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt(serialized, null));

        assertThat(exception.getMessage(), containsString("Failed to parse JWE payload"));
    }

    @Test
    void decryptsFlattenedJsonSerializationWithEmptyTopLevelHeader() throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String compact = encrypt("flattened-empty-header-secret", keyPair.getPublic(), kid);
        JWEObjectJSON parsed = new JWEObjectJSON(JWEObject.parse(compact));

        Map<String, Object> json = new HashMap<>(parsed.toFlattenedJSONObject());
        json.put("header", Map.of());

        String serialized = JSONObjectUtils.toJSONString(json);

        assertEquals("flattened-empty-header-secret", engine.decrypt(serialized, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "\t", "\r", "\n"})
    void rejectsJweContainingWhitespace(String whitespace) throws Exception {
        String kid = computeKeyId(keyPair.getPrivate());
        String encrypted = encrypt("test", keyPair.getPublic(), kid);
        String wrapped = encrypted.substring(0, 20) + whitespace + encrypted.substring(20);

        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt(wrapped, null));

        assertTrue(
                exception.getMessage().contains("must not contain whitespace"),
                "Exception message should mention whitespace restriction");
    }

    @ParameterizedTest
    @MethodSource("missingHeaderJwes")
    void rejectsMissingAlgOrEncInHeader(String invalidJwe) {
        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt(invalidJwe, null));

        assertTrue(exception.getMessage().contains("Failed to parse JWE payload"));
    }

    @ParameterizedTest
    @MethodSource("unsupportedHeaders")
    void rejectsUnsupportedJweHeaderParameters(JWEHeader header) throws Exception {
        String ciphertext = encrypt("secret", keyPair.getPublic(), header);

        GeneralSecurityException exception =
                assertThrows(GeneralSecurityException.class, () -> engine.decrypt(ciphertext, null));

        assertTrue(exception.getMessage().contains("unsupported parameters"));
    }

    @ParameterizedTest
    @MethodSource("emptyPayloads")
    void rejectsNullOrBlankJwePayload(String encryptedData) {
        IllegalArgumentException exception =
                assertThrows(IllegalArgumentException.class, () -> engine.decrypt(encryptedData, null));

        assertEquals("JWE payload must not be empty.", exception.getMessage());
    }

    private static Stream<Arguments> missingHeaderJwes() {
        String dummy = new Base64URL("dummy").toString();
        String missingAlg = new Base64URL("{\"enc\":\"A256GCM\",\"kid\":\"test-kid\"}").toString();
        String missingEnc = new Base64URL("{\"alg\":\"RSA-OAEP-256\",\"kid\":\"test-kid\"}").toString();

        return Stream.of(
                Arguments.of(format("%s.%s.%s.%s.%s", missingAlg, dummy, dummy, dummy, dummy)),
                Arguments.of(format("%s.%s.%s.%s.%s", missingEnc, dummy, dummy, dummy, dummy)));
    }

    private static Stream<Arguments> unsupportedHeaders() throws Exception {
        String kid = "test-kid";

        JWK dummyJwk = new RSAKey.Builder(new Base64URL("dummy-n"), new Base64URL("dummy-e")).build();

        return Stream.of(
                arguments(new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                        .keyID(kid)
                        .jwkURL(new URI("https://example.com/jku"))
                        .build()),
                arguments(new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                        .keyID(kid)
                        .jwk(dummyJwk)
                        .build()),
                arguments(new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                        .keyID(kid)
                        .x509CertURL(new URI("https://example.com/x5u"))
                        .build()),
                arguments(new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                        .keyID(kid)
                        .x509CertChain(List.of(new Base64("dummy-cert-data")))
                        .build()),
                arguments(new JWEHeader.Builder(RSA_OAEP_256, A256GCM)
                        .keyID(kid)
                        .customParam("custom", "value")
                        .build()));
    }

    private static Stream<Arguments> emptyPayloads() {
        return Stream.of(arguments((String) null), arguments(""), arguments(" "), arguments("\t\n"));
    }

    private static KeyPair generateKeyPair(int keySize) throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(keySize);
        return generator.generateKeyPair();
    }

    private static String encrypt(String plaintext, PublicKey publicKey, String kid) throws Exception {
        JWEHeader header =
                new JWEHeader.Builder(RSA_OAEP_256, A256GCM).keyID(kid).build();

        JWEObject jwe = new JWEObject(header, new Payload(plaintext));
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) publicKey));

        return jwe.serialize();
    }

    private static String encrypt(String plaintext, PublicKey publicKey, JWEHeader header) throws Exception {
        JWEObject jwe = new JWEObject(header, new Payload(plaintext));
        jwe.encrypt(new RSAEncrypter((RSAPublicKey) publicKey));
        return jwe.serialize();
    }

    private static String encryptJson(String plaintext, PublicKey publicKey, String kid, boolean general)
            throws Exception {
        JWEHeader header =
                new JWEHeader.Builder(RSA_OAEP_256, A256GCM).keyID(kid).build();
        JWEObject compact = new JWEObject(header, new Payload(plaintext));
        compact.encrypt(new RSAEncrypter((RSAPublicKey) publicKey));

        JWEObjectJSON json = new JWEObjectJSON(compact);
        return general ? json.serializeGeneral() : json.serializeFlattened();
    }

    private static String formatPrivateKeyPem(PrivateKey privateKey) {
        String encodedKey = getMimeEncoder(64, new byte[] {'\n'}).encodeToString(privateKey.getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + encodedKey + "\n-----END PRIVATE KEY-----\n";
    }

    private static void writePrivateKey(Path path, PrivateKey privateKey) throws IOException {
        writeString(path, formatPrivateKeyPem(privateKey), UTF_8);
    }

    private static String computeKeyId(PrivateKey privateKey) throws GeneralSecurityException {
        RSAPrivateCrtKey key = (RSAPrivateCrtKey) privateKey;
        RSAPublicKeySpec publicKeySpec = new RSAPublicKeySpec(key.getModulus(), key.getPublicExponent());
        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        PublicKey publicKey = keyFactory.generatePublic(publicKeySpec);

        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(publicKey.getEncoded());
        byte[] truncated = Arrays.copyOf(hash, 8);

        return getUrlEncoder().withoutPadding().encodeToString(truncated);
    }

    private static PrivateKey parsePrivateKey(String pem) throws GeneralSecurityException {
        String base64 = pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s+", "");
        byte[] decoded = getDecoder().decode(base64);
        if (pem.contains("BEGIN RSA PRIVATE KEY")) {
            decoded = wrapPkcs1ToPkcs8(decoded);
        }
        PKCS8EncodedKeySpec keySpec = new PKCS8EncodedKeySpec(decoded);
        return KeyFactory.getInstance("RSA").generatePrivate(keySpec);
    }

    private static byte[] wrapPkcs1ToPkcs8(byte[] pkcs1) {
        byte[] algId = new byte[] {
            0x30,
            0x0d,
            0x06,
            0x09,
            0x2a,
            (byte) 0x86,
            0x48,
            (byte) 0x86,
            (byte) 0xf7,
            0x0d,
            0x01,
            0x01,
            0x01,
            0x05,
            0x00
        };
        byte[] version = new byte[] {0x02, 0x01, 0x00};

        ByteArrayOutputStream octetStream = new ByteArrayOutputStream();
        octetStream.write(0x04);
        writeDerLength(octetStream, pkcs1.length);
        octetStream.write(pkcs1, 0, pkcs1.length);
        byte[] octetBytes = octetStream.toByteArray();

        ByteArrayOutputStream seqBody = new ByteArrayOutputStream();
        seqBody.write(version, 0, version.length);
        seqBody.write(algId, 0, algId.length);
        seqBody.write(octetBytes, 0, octetBytes.length);
        byte[] body = seqBody.toByteArray();

        ByteArrayOutputStream result = new ByteArrayOutputStream();
        result.write(0x30);
        writeDerLength(result, body.length);
        result.write(body, 0, body.length);
        return result.toByteArray();
    }

    private static void writeDerLength(ByteArrayOutputStream out, int length) {
        if (length < 128) {
            out.write(length);
        } else if (length < 256) {
            out.write(0x81);
            out.write(length);
        } else {
            out.write(0x82);
            out.write((length >> 8) & 0xff);
            out.write(length & 0xff);
        }
    }
}
