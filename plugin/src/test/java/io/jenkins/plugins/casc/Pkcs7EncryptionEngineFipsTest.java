package io.jenkins.plugins.casc;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.createTempFile;
import static java.nio.file.Files.writeString;
import static java.util.Base64.getDecoder;
import static java.util.Base64.getEncoder;
import static java.util.Base64.getMimeEncoder;
import static jenkins.security.FIPS140.useCompliantAlgorithms;
import static org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers.id_RSAES_OAEP;
import static org.bouncycastle.cms.CMSAlgorithm.AES256_CBC;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jenkins.plugins.casc.impl.Pkcs7EncryptionEngine;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.List;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1EncodableVector;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.BERSet;
import org.bouncycastle.asn1.cms.ContentInfo;
import org.bouncycastle.asn1.cms.EnvelopedData;
import org.bouncycastle.asn1.cms.KeyTransRecipientInfo;
import org.bouncycastle.asn1.cms.RecipientInfo;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.RSAESOAEPparams;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.cms.CMSEnvelopedData;
import org.bouncycastle.cms.CMSEnvelopedDataGenerator;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.jcajce.JceCMSContentEncryptorBuilder;
import org.bouncycastle.cms.jcajce.JceKeyTransRecipientInfoGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.jvnet.hudson.test.junit.jupiter.RealJenkinsExtension;

class Pkcs7EncryptionEngineFipsTest {

    private static final String SECRET = "pkcs7-fips-test-secret";
    private static final String KEY_PROPERTY = "casc.decryption.pkcs7.key.file";
    private static final String RSA_PKCS1 = PKCSObjectIdentifiers.rsaEncryption.getId();
    private static final String RSA_OAEP = id_RSAES_OAEP.getId();

    @RegisterExtension
    private final RealJenkinsExtension jenkins =
            new RealJenkinsExtension().javaOptions("-Djenkins.security.FIPS140.COMPLIANCE=true");

    @Test
    void rejectsRsaPkcs1V15KeyTransport() throws Throwable {
        jenkins.then(j -> {
            assertTrue(useCompliantAlgorithms());
            KeyPair keyPair = generateKeyPair();
            Path keyFile = configurePrivateKey(keyPair.getPrivate());

            try {
                GeneralSecurityException exception =
                        assertThrows(GeneralSecurityException.class, () -> new Pkcs7EncryptionEngine()
                                .decrypt(encryptCms(SECRET.getBytes(UTF_8), keyPair.getPublic()), null));

                assertThat(
                        exception.getMessage(),
                        containsString("RSA PKCS#1 v1.5 key transport is not supported in FIPS 140 compliance mode"));
            } finally {
                clearKeyFile(keyFile);
            }
        });
    }

    @Test
    void decryptsRsaOaepPayload() throws Throwable {
        jenkins.then(j -> {
            assertTrue(useCompliantAlgorithms());
            KeyPair keyPair = generateKeyPair();
            Path keyFile = configurePrivateKey(keyPair.getPrivate());

            try {
                String encrypted = encryptOaepCms(SECRET.getBytes(UTF_8), keyPair.getPublic());
                assertThat(new Pkcs7EncryptionEngine().decrypt(encrypted, null), equalTo(SECRET));
            } finally {
                clearKeyFile(keyFile);
            }
        });
    }

    @Test
    void skipsPkcs1RecipientAndDecryptsLaterOaepRecipient() throws Throwable {
        jenkins.then(j -> {
            assertTrue(useCompliantAlgorithms());
            KeyPair keyPair = generateKeyPair();
            Path keyFile = configurePrivateKey(keyPair.getPrivate());

            try {
                String encrypted =
                        encryptCmsWithRecipients(SECRET.getBytes(UTF_8), keyPair.getPublic(), keyPair.getPublic());
                assertThat(recipientAlgorithms(encrypted), contains(RSA_PKCS1, RSA_OAEP));
                assertThat(new Pkcs7EncryptionEngine().decrypt(encrypted, null), equalTo(SECRET));
            } finally {
                clearKeyFile(keyFile);
            }
        });
    }

    @Test
    void reportsFipsDiagnosticWhenOaepRecipientCannotBeDecrypted() throws Throwable {
        jenkins.then(j -> {
            assertTrue(useCompliantAlgorithms());
            KeyPair configuredKeyPair = generateKeyPair();
            KeyPair unavailableKeyPair = generateKeyPair();
            Path keyFile = configurePrivateKey(configuredKeyPair.getPrivate());

            try {
                String encrypted = encryptCmsWithRecipients(
                        SECRET.getBytes(UTF_8), configuredKeyPair.getPublic(), unavailableKeyPair.getPublic());
                assertThat(recipientAlgorithms(encrypted), contains(RSA_PKCS1, RSA_OAEP));

                GeneralSecurityException exception = assertThrows(
                        GeneralSecurityException.class, () -> new Pkcs7EncryptionEngine().decrypt(encrypted, null));
                assertThat(
                        exception.getMessage(),
                        containsString("RSA PKCS#1 v1.5 key transport is not supported in FIPS 140 compliance mode"));
            } finally {
                clearKeyFile(keyFile);
            }
        });
    }

    private static Path configurePrivateKey(PrivateKey privateKey) throws Exception {
        Path keyFile = createTempFile("casc-pkcs7-fips", ".pem");
        String encoded = getMimeEncoder(64, new byte[] {'\n'}).encodeToString(privateKey.getEncoded());
        writeString(keyFile, "-----BEGIN PRIVATE KEY-----\n" + encoded + "\n-----END PRIVATE KEY-----\n", UTF_8);
        System.setProperty(KEY_PROPERTY, keyFile.toAbsolutePath().toString());
        return keyFile;
    }

    private static void clearKeyFile(Path keyFile) throws Exception {
        System.clearProperty(KEY_PROPERTY);
        Files.deleteIfExists(keyFile);
    }

    private static KeyPair generateKeyPair() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String encryptCms(byte[] plaintext, PublicKey recipientPublicKey) throws Exception {
        CMSEnvelopedDataGenerator generator = new CMSEnvelopedDataGenerator();
        generator.addRecipientInfoGenerator(new JceKeyTransRecipientInfoGenerator(new byte[] {1}, recipientPublicKey));
        CMSEnvelopedData envelopedData = generator.generate(
                new CMSProcessableByteArray(plaintext),
                new JceCMSContentEncryptorBuilder(AES256_CBC).build());
        return getEncoder().encodeToString(envelopedData.getEncoded());
    }

    private static String encryptOaepCms(byte[] plaintext, PublicKey recipientPublicKey) throws Exception {
        CMSEnvelopedDataGenerator generator = new CMSEnvelopedDataGenerator();
        generator.addRecipientInfoGenerator(new JceKeyTransRecipientInfoGenerator(
                new byte[] {1},
                new AlgorithmIdentifier(id_RSAES_OAEP, new RSAESOAEPparams()),
                recipientPublicKey));
        CMSEnvelopedData envelopedData = generator.generate(
                new CMSProcessableByteArray(plaintext),
                new JceCMSContentEncryptorBuilder(AES256_CBC).build());
        return getEncoder().encodeToString(envelopedData.getEncoded());
    }

    private static String encryptCmsWithRecipients(byte[] plaintext, PublicKey pkcs1PublicKey, PublicKey oaepPublicKey)
            throws Exception {
        CMSEnvelopedDataGenerator generator = new CMSEnvelopedDataGenerator();
        generator.addRecipientInfoGenerator(new JceKeyTransRecipientInfoGenerator(new byte[] {1}, pkcs1PublicKey));
        generator.addRecipientInfoGenerator(new JceKeyTransRecipientInfoGenerator(
                new byte[] {2},
                new AlgorithmIdentifier(id_RSAES_OAEP, new RSAESOAEPparams()),
                oaepPublicKey));
        CMSEnvelopedData generated = generator.generate(
                new CMSProcessableByteArray(plaintext),
                new JceCMSContentEncryptorBuilder(AES256_CBC).build());

        ContentInfo contentInfo = ContentInfo.getInstance(ASN1Primitive.fromByteArray(generated.getEncoded()));
        EnvelopedData envelopedData = EnvelopedData.getInstance(contentInfo.getContent());
        ASN1ObjectIdentifier firstAlgorithm = PKCSObjectIdentifiers.rsaEncryption;
        ASN1EncodableVector orderedRecipients = new ASN1EncodableVector();
        addRecipientWithAlgorithm(envelopedData, orderedRecipients, firstAlgorithm);
        addRecipientWithAlgorithm(envelopedData, orderedRecipients, id_RSAES_OAEP);

        EnvelopedData orderedEnvelopedData = new EnvelopedData(
                envelopedData.getOriginatorInfo(),
                new BERSet(orderedRecipients),
                envelopedData.getEncryptedContentInfo(),
                envelopedData.getUnprotectedAttrs());
        ContentInfo orderedContentInfo = new ContentInfo(contentInfo.getContentType(), orderedEnvelopedData);
        return getEncoder().encodeToString(orderedContentInfo.getEncoded("BER"));
    }

    private static void addRecipientWithAlgorithm(
            EnvelopedData envelopedData, ASN1EncodableVector recipients, ASN1ObjectIdentifier algorithm) {
        for (ASN1Encodable recipient : envelopedData.getRecipientInfos()) {
            RecipientInfo recipientInfo = RecipientInfo.getInstance(recipient);
            KeyTransRecipientInfo keyTransRecipientInfo = KeyTransRecipientInfo.getInstance(recipientInfo.getInfo());
            if (algorithm.equals(
                    keyTransRecipientInfo.getKeyEncryptionAlgorithm().getAlgorithm())) {
                recipients.add(recipientInfo);
                return;
            }
        }
        throw new AssertionError("Generated CMS payload did not contain " + algorithm);
    }

    private static List<String> recipientAlgorithms(String encrypted) throws Exception {
        CMSEnvelopedData envelopedData = new CMSEnvelopedData(getDecoder().decode(encrypted));
        List<String> algorithms = new ArrayList<>();
        for (var recipient : envelopedData.getRecipientInfos().getRecipients()) {
            algorithms.add(recipient.getKeyEncryptionAlgOID());
        }
        return algorithms;
    }
}
