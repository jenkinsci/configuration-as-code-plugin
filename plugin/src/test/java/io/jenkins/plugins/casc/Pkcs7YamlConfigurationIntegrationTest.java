package io.jenkins.plugins.casc;

import static com.nimbusds.jose.EncryptionMethod.A256GCM;
import static com.nimbusds.jose.JWEAlgorithm.RSA_OAEP_256;
import static io.jenkins.plugins.casc.ConfigurationAsCode.get;
import static io.jenkins.plugins.casc.impl.Pkcs7EncryptionEngine.KEY_ENV;
import static io.jenkins.plugins.casc.impl.Pkcs7EncryptionEngine.KEY_PROP;
import static java.lang.System.clearProperty;
import static java.lang.System.getProperty;
import static java.lang.System.setProperty;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.writeString;
import static java.util.Base64.getEncoder;
import static java.util.Base64.getMimeEncoder;
import static java.util.Base64.getUrlEncoder;
import static org.bouncycastle.cms.CMSAlgorithm.AES256_CBC;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;

import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSAEncrypter;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;
import org.bouncycastle.cms.CMSEnvelopedData;
import org.bouncycastle.cms.CMSEnvelopedDataGenerator;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.jcajce.JceCMSContentEncryptorBuilder;
import org.bouncycastle.cms.jcajce.JceKeyTransRecipientInfoGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;

@WithJenkins
@ExtendWith(SystemStubsExtension.class)
class Pkcs7YamlConfigurationIntegrationTest {

    @SystemStub
    private final EnvironmentVariables environmentVariables = new EnvironmentVariables();

    @TempDir
    private Path tempDir;

    private String originalKeyProperty;

    @BeforeEach
    void clearExternalKeyConfiguration() {
        originalKeyProperty = getProperty(KEY_PROP);
        clearProperty(KEY_PROP);
        environmentVariables.set(KEY_ENV, null);
    }

    @AfterEach
    void restoreExternalKeyConfiguration() {
        if (originalKeyProperty == null) {
            clearProperty(KEY_PROP);
        } else {
            setProperty(KEY_PROP, originalKeyProperty);
        }
    }

    @Test
    void configureDecryptsPkcs7RegardlessOfYamlSectionOrderAndOmitsKeyFromExport(JenkinsRule j) throws Exception {

        RsaFixture fixture = new RsaFixture(tempDir, "pkcs7-primary.pem");

        String firstSecret = "pkcs7-decryption-first-secret";
        String secondSecret = "pkcs7-jenkins-first-secret";

        String decryptionFirstYaml = """
                configuration-as-code:
                  decryption:
                    pkcs7:
                      keyFile: "%s"
                jenkins:
                  systemMessage: "${decrypt:pkcs7:%s}"
                """.formatted(yamlPath(fixture.keyFile), fixture.encryptPkcs7(firstSecret));

        Path firstConfig = writeYaml("decryption-first.yaml", decryptionFirstYaml);
        get().configure(firstConfig.toUri().toString());

        assertThat(j.jenkins.getSystemMessage(), equalTo(firstSecret));

        String jenkinsFirstYaml = """
                jenkins:
                  systemMessage: "${decrypt:pkcs7:%s}"
                configuration-as-code:
                  decryption:
                    pkcs7:
                      keyFile: "%s"
                """.formatted(fixture.encryptPkcs7(secondSecret), yamlPath(fixture.keyFile));

        Path secondConfig = writeYaml("jenkins-first.yaml", jenkinsFirstYaml);
        get().configure(secondConfig.toUri().toString());

        assertThat(j.jenkins.getSystemMessage(), equalTo(secondSecret));

        ByteArrayOutputStream exportStream = new ByteArrayOutputStream();
        get().export(exportStream);

        String exported = exportStream.toString(UTF_8);

        assertThat(exported, containsString(secondSecret));
        assertThat(exported, not(containsString("decryption:")));
        assertThat(exported, not(containsString(yamlPath(fixture.keyFile))));
    }

    @Test
    void configureSupportsJweAndPkcs7Simultaneously(JenkinsRule j) throws Exception {
        RsaFixture jweFixture = new RsaFixture(tempDir, "jwe-key.pem");
        RsaFixture pkcs7Fixture = new RsaFixture(tempDir, "pkcs7-key.pem");

        String jweSecret = "jwe-secret";
        String pkcs7Secret = "pkcs7-secret";

        String yaml = """
                configuration-as-code:
                  decryption:
                    jwe:
                      keyFile: "%s"
                    pkcs7:
                      keyFile: "%s"
                jenkins:
                  systemMessage: "${decrypt:jwe:%s}-${decrypt:pkcs7:%s}"
                """.formatted(
                        yamlPath(jweFixture.keyFile),
                        yamlPath(pkcs7Fixture.keyFile),
                        jweFixture.encryptJwe(jweSecret),
                        pkcs7Fixture.encryptPkcs7(pkcs7Secret));

        Path config = writeYaml("combined-decryption.yaml", yaml);
        get().configure(config.toUri().toString());

        assertThat(j.jenkins.getSystemMessage(), equalTo(jweSecret + "-" + pkcs7Secret));
    }

    private Path writeYaml(String fileName, String content) throws Exception {
        Path file = tempDir.resolve(fileName);
        writeString(file, content, UTF_8);
        return file;
    }

    private static String yamlPath(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }

    private static final class RsaFixture {
        final KeyPair keyPair;
        final Path keyFile;
        private final String kid;

        RsaFixture(Path directory, String fileName) throws Exception {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            keyPair = generator.generateKeyPair();

            keyFile = directory.resolve(fileName);

            String encodedPrivateKey = getMimeEncoder(64, new byte[] {'\n'})
                    .encodeToString(keyPair.getPrivate().getEncoded());

            writeString(
                    keyFile,
                    "-----BEGIN PRIVATE KEY-----\n" + encodedPrivateKey + "\n-----END PRIVATE KEY-----\n",
                    UTF_8);

            RSAPrivateCrtKey privateKey = (RSAPrivateCrtKey) keyPair.getPrivate();

            RSAPublicKeySpec publicKeySpec =
                    new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent());

            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(KeyFactory.getInstance("RSA")
                            .generatePublic(publicKeySpec)
                            .getEncoded());

            kid = getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(hash, 8));
        }

        String encryptJwe(String plaintext) throws Exception {
            JWEHeader header =
                    new JWEHeader.Builder(RSA_OAEP_256, A256GCM).keyID(kid).build();

            JWEObject jwe = new JWEObject(header, new Payload(plaintext));
            jwe.encrypt(new RSAEncrypter((RSAPublicKey) keyPair.getPublic()));

            return jwe.serialize();
        }

        String encryptPkcs7(String plaintext) throws Exception {
            CMSEnvelopedDataGenerator generator = new CMSEnvelopedDataGenerator();

            generator.addRecipientInfoGenerator(
                    new JceKeyTransRecipientInfoGenerator(new byte[] {1}, keyPair.getPublic()));

            CMSEnvelopedData envelopedData = generator.generate(
                    new CMSProcessableByteArray(plaintext.getBytes(UTF_8)),
                    new JceCMSContentEncryptorBuilder(AES256_CBC).build());

            return getEncoder().encodeToString(envelopedData.getEncoded());
        }
    }
}
