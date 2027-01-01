package io.jenkins.plugins.casc.impl.secrets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables;
import uk.org.webcompere.systemstubs.jupiter.SystemStub;
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension;

@ExtendWith(SystemStubsExtension.class)
class PropertiesSecretSourceTest {

    @SystemStub
    private EnvironmentVariables environmentVariables = new EnvironmentVariables();

    @TempDir
    private Path tempDir;

    @Test
    void readsUtf8Secrets() throws Exception {
        Path secretsFile = tempDir.resolve("secrets.properties");
        Files.writeString(secretsFile, "testpassword = café\nascii = plain123\n", StandardCharsets.UTF_8);

        PropertiesSecretSource source = load(secretsFile);

        assertEquals("café", source.reveal("testpassword").orElseThrow());
        assertEquals("plain123", source.reveal("ascii").orElseThrow());
    }

    @Test
    void readsEscapedSecrets() throws Exception {
        Path secretsFile = tempDir.resolve("secrets.properties");
        Files.writeString(secretsFile, "escaped = caf\\u00e9\n", StandardCharsets.UTF_8);

        PropertiesSecretSource source = load(secretsFile);

        assertEquals("café", source.reveal("escaped").orElseThrow());
    }

    private PropertiesSecretSource load(Path secretsFile) {
        environmentVariables.set("SECRETS_FILE", secretsFile.toString());
        PropertiesSecretSource source = new PropertiesSecretSource();
        source.init();
        return source;
    }
}
