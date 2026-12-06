package io.jenkins.plugins.casc.impl;

import static java.nio.ByteBuffer.wrap;
import static java.nio.charset.CodingErrorAction.REPORT;
import static java.nio.charset.StandardCharsets.UTF_8;

import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.model.Scalar;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.function.Function;

/** Loads and caches a configured external decryption key file. */
final class DecryptionKeyFileLoader<T> {

    static final long MAX_KEY_FILE_SIZE_BYTES = 65536;

    @FunctionalInterface
    interface KeyParser<T> {
        T parse(String keyPem) throws GeneralSecurityException;
    }

    // lgtm[jenkins/plaintext-storage]
    // Descriptive label used only in error messages
    private final String keyLabel;
    private final String propertyName;
    private final String environmentName;
    private final String yamlPathDescription;
    private final Function<ConfigurationContext, String> yamlPathResolver;

    private T cachedKeys;
    private byte[] cachedContentHash;

    DecryptionKeyFileLoader(
            String keyLabel,
            String propertyName,
            String environmentName,
            String yamlPathDescription,
            Function<ConfigurationContext, String> yamlPathResolver) {
        this.keyLabel = keyLabel;
        this.propertyName = propertyName;
        this.environmentName = environmentName;
        this.yamlPathDescription = yamlPathDescription;
        this.yamlPathResolver = yamlPathResolver;
    }

    synchronized T load(ConfigurationContext context, KeyParser<T> parser)
            throws GeneralSecurityException, IOException {
        File keyFile = resolveKeyFile(context);
        byte[] keyBytes;

        try (InputStream input = Files.newInputStream(keyFile.toPath())) {
            keyBytes = input.readNBytes((int) MAX_KEY_FILE_SIZE_BYTES + 1);
        }

        if (keyBytes.length > MAX_KEY_FILE_SIZE_BYTES) {
            throw new GeneralSecurityException(
                    keyLabel + " key file exceeds the maximum allowed size (64KB). Check configuration.");
        }

        byte[] newHash = MessageDigest.getInstance("SHA-256").digest(keyBytes);
        if (cachedKeys != null && Arrays.equals(newHash, cachedContentHash)) {
            return cachedKeys;
        }

        String keyPem = decodeUtf8(keyBytes);
        if (keyPem.startsWith("\uFEFF")) {
            keyPem = keyPem.substring(1);
        }

        T parsedKeys = parser.parse(keyPem);
        cachedKeys = parsedKeys;
        cachedContentHash = newHash;
        return parsedKeys;
    }

    static String decodeUtf8(byte[] bytes) throws GeneralSecurityException {
        return decodeUtf8(bytes, "Key file is not valid UTF-8.");
    }

    static String decodeUtf8(byte[] bytes, String errorMessage) throws GeneralSecurityException {
        CharsetDecoder decoder = UTF_8.newDecoder().onMalformedInput(REPORT).onUnmappableCharacter(REPORT);
        try {
            return decoder.decode(wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new GeneralSecurityException(errorMessage, e);
        }
    }

    private File resolveKeyFile(ConfigurationContext context) {
        String keyPath = System.getProperty(propertyName);
        String source = "system property '" + propertyName + "'";

        if (keyPath == null || keyPath.isBlank()) {
            keyPath = System.getenv(environmentName);
            source = "environment variable '" + environmentName + "'";
        }

        String yamlKeyPath = context == null ? null : yamlPathResolver.apply(context);
        if ((keyPath == null || keyPath.isBlank()) && yamlKeyPath != null) {
            keyPath = yamlKeyPath;
            source = "YAML '" + yamlPathDescription + "'";
        }

        if (keyPath == null || keyPath.isBlank()) {
            throw new IllegalStateException(keyLabel + " key file is not configured. Set either the system property '"
                    + propertyName
                    + "', the environment variable '"
                    + environmentName
                    + "', or configure '"
                    + yamlPathDescription
                    + "'.");
        }

        if (context != null && yamlKeyPath != null && !source.startsWith("YAML ")) {
            context.warning(new Scalar(keyPath), source + " overrides YAML '" + yamlPathDescription + "'.");
        }

        return validateKeyFile(keyPath, source);
    }

    private File validateKeyFile(String keyPath, String source) {
        File keyFile = new File(keyPath);
        if (!keyFile.isAbsolute()) {
            throw new IllegalStateException(keyLabel + " key file path must be absolute.");
        }
        if (!keyFile.exists()) {
            throw new IllegalStateException(
                    keyLabel + " key file from " + source + " does not exist at path: " + keyFile.getAbsolutePath());
        }
        if (!keyFile.isFile()) {
            throw new IllegalStateException(
                    keyLabel + " key file from " + source + " is not a regular file: " + keyFile.getAbsolutePath());
        }
        if (!keyFile.canRead()) {
            throw new IllegalStateException(
                    keyLabel + " key file from " + source + " is not readable: " + keyFile.getAbsolutePath());
        }
        return keyFile;
    }
}
