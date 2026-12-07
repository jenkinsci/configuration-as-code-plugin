package io.jenkins.plugins.casc.impl;

import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.model.Scalar;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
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

    // Descriptive label used only in error messages
    // lgtm[jenkins/plaintext-storage]
    private final String keyLabel;
    private final String propertyName;
    private final String environmentName;
    private final String yamlPathDescription;
    private final Function<ConfigurationContext, String> yamlPathResolver;
    private final boolean requireAbsolutePath;

    private T cachedKeys;
    private byte[] cachedContentHash;

    DecryptionKeyFileLoader(
            String keyLabel,
            String propertyName,
            String environmentName,
            String yamlPathDescription,
            Function<ConfigurationContext, String> yamlPathResolver,
            boolean requireAbsolutePath) {
        this.keyLabel = keyLabel;
        this.propertyName = propertyName;
        this.environmentName = environmentName;
        this.yamlPathDescription = yamlPathDescription;
        this.yamlPathResolver = yamlPathResolver;
        this.requireAbsolutePath = requireAbsolutePath;
    }

    synchronized T load(ConfigurationContext context, KeyParser<T> parser)
            throws GeneralSecurityException, IOException {
        File keyFile = resolveKeyFile(context);
        byte[] keyBytes;

        try (InputStream input = Files.newInputStream(keyFile.toPath())) {
            keyBytes = input.readNBytes((int) MAX_KEY_FILE_SIZE_BYTES + 1);
        }

        if (keyBytes.length > MAX_KEY_FILE_SIZE_BYTES) {
            throw new DecryptionKeyFileLoadingException(
                    keyLabel + " key file exceeds the maximum allowed size (64KB). Check configuration.");
        }

        byte[] newHash = MessageDigest.getInstance("SHA-256").digest(keyBytes);
        if (cachedKeys != null && Arrays.equals(newHash, cachedContentHash)) {
            return cachedKeys;
        }

        String keyPem;
        try {
            keyPem = DecryptionUtils.decodeUtf8(keyBytes, "Key file is not valid UTF-8.");
        } catch (GeneralSecurityException e) {
            throw new DecryptionKeyFileLoadingException(e.getMessage(), e.getCause() == null ? e : e.getCause());
        }
        if (keyPem.startsWith("\uFEFF")) {
            keyPem = keyPem.substring(1);
        }

        T parsedKeys = parser.parse(keyPem);
        cachedKeys = parsedKeys;
        cachedContentHash = newHash;
        return parsedKeys;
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
        if (requireAbsolutePath && !keyFile.isAbsolute()) {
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
