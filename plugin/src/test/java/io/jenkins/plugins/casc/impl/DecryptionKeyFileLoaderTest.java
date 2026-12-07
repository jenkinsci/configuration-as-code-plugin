package io.jenkins.plugins.casc.impl;

import static java.lang.System.setProperty;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.Files.write;
import static java.nio.file.Files.writeString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DecryptionKeyFileLoaderTest {

    private static final String PROPERTY = "casc.test.decryption.key.file";

    @TempDir
    Path tempDir;

    @AfterEach
    void clearProperty() {
        System.clearProperty(PROPERTY);
    }

    @Test
    void cachesParsedKeysUntilFileContentsChange() throws Exception {
        Path keyFile = tempDir.resolve("keys.pem");
        writeString(keyFile, "first", UTF_8);
        setProperty(PROPERTY, keyFile.toAbsolutePath().toString());

        DecryptionKeyFileLoader<Object> loader = loader();
        AtomicInteger parses = new AtomicInteger();
        Object first = loader.load(null, ignored -> {
            parses.incrementAndGet();
            return new Object();
        });

        assertSame(first, loader.load(null, ignored -> {
            parses.incrementAndGet();
            return new Object();
        }));
        assertEquals(1, parses.get());

        writeString(keyFile, "second", UTF_8);
        loader.load(null, ignored -> {
            parses.incrementAndGet();
            return new Object();
        });
        assertEquals(2, parses.get());
    }

    @Test
    void doesNotCacheAParserFailure() throws Exception {
        Path keyFile = tempDir.resolve("keys.pem");
        writeString(keyFile, "key", UTF_8);
        setProperty(PROPERTY, keyFile.toAbsolutePath().toString());

        DecryptionKeyFileLoader<Object> loader = loader();
        assertThrows(
                GeneralSecurityException.class,
                () -> loader.load(null, ignored -> {
                    throw new GeneralSecurityException("parse failed");
                }));

        AtomicInteger parses = new AtomicInteger();
        loader.load(null, ignored -> {
            parses.incrementAndGet();
            return new Object();
        });
        assertEquals(1, parses.get());
    }

    @Test
    void stripsBomBeforeParsing() throws Exception {
        Path keyFile = tempDir.resolve("keys.pem");
        writeString(keyFile, "\uFEFFkey", UTF_8);
        setProperty(PROPERTY, keyFile.toAbsolutePath().toString());

        DecryptionKeyFileLoader<String> loader = loader();
        String parsed = loader.load(null, value -> value);

        assertEquals("key", parsed);
    }

    @Test
    void rejectsMalformedKeyFileUtf8() throws Exception {
        Path keyFile = tempDir.resolve("keys.pem");
        write(keyFile, new byte[] {(byte) 0xC3, 0x28});
        setProperty(PROPERTY, keyFile.toAbsolutePath().toString());

        DecryptionKeyFileLoadingException exception =
                assertThrows(DecryptionKeyFileLoadingException.class, () -> loader().load(null, value -> value));

        assertEquals("Key file is not valid UTF-8.", exception.getMessage());
        assertEquals("MalformedInputException", exception.getCause().getClass().getSimpleName());
    }

    @Test
    void rejectsOversizedKeyFileAsLoadingFailure() throws Exception {
        Path keyFile = tempDir.resolve("keys.pem");
        write(keyFile, new byte[(int) DecryptionKeyFileLoader.MAX_KEY_FILE_SIZE_BYTES + 1]);
        setProperty(PROPERTY, keyFile.toAbsolutePath().toString());

        DecryptionKeyFileLoadingException exception =
                assertThrows(DecryptionKeyFileLoadingException.class, () -> loader().load(null, value -> value));

        assertEquals(
                "Test decryption key file exceeds the maximum allowed size (64KB). Check configuration.",
                exception.getMessage());
    }

    private static <T> DecryptionKeyFileLoader<T> loader() {
        return new DecryptionKeyFileLoader<>(
                "Test decryption",
                PROPERTY,
                "CASC_TEST_DECRYPTION_KEY_FILE",
                "configuration-as-code.decryption.test.keyFile",
                ignored -> null,
                true);
    }
}
