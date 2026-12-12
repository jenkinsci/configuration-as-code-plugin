package io.jenkins.plugins.casc.impl.configurators;

import static io.jenkins.plugins.casc.ConfigurationAsCode.get;
import static java.nio.file.Files.createTempFile;
import static java.nio.file.Files.deleteIfExists;
import static java.nio.file.Files.writeString;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import io.jenkins.plugins.casc.ObsoleteConfigurationMonitor;
import io.jenkins.plugins.casc.UnknownAttributesException;
import java.nio.file.Path;
import java.util.List;
import jenkins.model.JenkinsLocationConfiguration;
import org.junit.Rule;
import org.junit.Test;
import org.jvnet.hudson.test.JenkinsRule;

public class GlobalConfigurationCategoryConfiguratorTest {

    @Rule
    public JenkinsRule j = new JenkinsRule();

    @Test
    public void shouldSkipUnknownGlobalConfigurationAndReportWarning() throws Exception {
        String url = "https://jenkins.example.test/";

        String yaml = """
                configuration-as-code:
                  unknown: warn

                unclassified:
                  location:
                    url: "%s"
                  removedPluginConfiguration:
                    enabled: true
                """.formatted(url);

        configureWithYaml(yaml);

        // The known global configuration must still be applied.
        assertEquals(url, JenkinsLocationConfiguration.get().getUrl());

        // The unavailable configuration must be reported.
        List<ObsoleteConfigurationMonitor.Error> errors =
                ObsoleteConfigurationMonitor.get().getErrors();

        assertEquals(1, errors.size());
        assertTrue(errors.getFirst().message.contains("removedPluginConfiguration"));
        assertTrue(errors.getFirst().message.contains("unclassified"));
        assertNotNull(errors.getFirst().source);
    }

    @Test
    public void shouldRejectUnknownGlobalConfigurationWhenUnknownRejectEnabled() {
        String yaml = """
                configuration-as-code:
                  unknown: reject

                unclassified:
                  removedPluginConfiguration:
                    enabled: true
                """;

        UnknownAttributesException exception =
                assertThrows(UnknownAttributesException.class, () -> configureWithYaml(yaml));

        assertTrue(exception.getMessage().contains("removedPluginConfiguration"));
    }

    @Test
    public void shouldStillRejectInvalidNestedAttributesOfKnownConfiguration() {
        String yaml = """
                configuration-as-code:
                  unknown: reject

                unclassified:
                  location:
                    unexpectedAttribute: true
                """;

        UnknownAttributesException exception =
                assertThrows(UnknownAttributesException.class, () -> configureWithYaml(yaml));

        assertTrue(exception.getMessage().contains("unexpectedAttribute"));
    }

    @Test
    public void shouldReportMultipleUnknownGlobalConfigurations() throws Exception {
        String yaml = """
                configuration-as-code:
                  unknown: warn

                unclassified:
                  removedPluginOne:
                    enabled: true
                  removedPluginTwo:
                    enabled: false
                """;

        configureWithYaml(yaml);

        List<ObsoleteConfigurationMonitor.Error> errors =
                ObsoleteConfigurationMonitor.get().getErrors();

        assertEquals(2, errors.size());

        assertTrue(errors.stream().anyMatch(error -> error.message.contains("removedPluginOne")));

        assertTrue(errors.stream().anyMatch(error -> error.message.contains("removedPluginTwo")));
    }

    @Test
    public void shouldDeduplicateWarningsDuringValidationAndApplication() throws Exception {
        String yaml = """
                configuration-as-code:
                  unknown: warn

                unclassified:
                  removedPluginConfiguration:
                    enabled: true
                """;

        configureWithYaml(yaml);

        // The same warning can be generated during validation and application,
        // but the monitor should contain only one entry.
        assertEquals(1, ObsoleteConfigurationMonitor.get().getErrors().size());
    }

    @Test
    public void shouldClearPreviousWarningsOnNextConfiguration() throws Exception {
        String yamlWithUnknownConfiguration = """
                configuration-as-code:
                  unknown: warn

                unclassified:
                  removedPluginConfiguration:
                    enabled: true
                """;

        configureWithYaml(yamlWithUnknownConfiguration);

        assertFalse(ObsoleteConfigurationMonitor.get().getErrors().isEmpty());

        String validYaml = """
                jenkins:
                  systemMessage: "Configuration reloaded successfully"
                """;

        configureWithYaml(validYaml);

        assertTrue(ObsoleteConfigurationMonitor.get().getErrors().isEmpty());
    }

    private void configureWithYaml(String yaml) throws Exception {
        Path yamlFile = createTempFile("casc-test", ".yaml");

        try {
            writeString(yamlFile, yaml);
            get().configure(yamlFile.toUri().toString());
        } finally {
            deleteIfExists(yamlFile);
        }
    }
}
