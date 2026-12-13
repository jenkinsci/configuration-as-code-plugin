package io.jenkins.plugins.casc.impl.configurators;

import static io.jenkins.plugins.casc.ConfigurationAsCode.get;
import static java.nio.file.Files.createTempFile;
import static java.nio.file.Files.deleteIfExists;
import static java.nio.file.Files.writeString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.Extension;
import io.jenkins.plugins.casc.ObsoleteConfigurationMonitor;
import io.jenkins.plugins.casc.UnknownAttributesException;
import io.jenkins.plugins.casc.misc.JenkinsConfiguredWithCodeRule;
import io.jenkins.plugins.casc.misc.junit.jupiter.WithJenkinsConfiguredWithCode;
import java.nio.file.Path;
import java.util.List;
import jenkins.model.GlobalConfiguration;
import jenkins.model.JenkinsLocationConfiguration;
import org.jenkinsci.Symbol;
import org.junit.jupiter.api.Test;
import org.kohsuke.stapler.DataBoundSetter;

@WithJenkinsConfiguredWithCode
public class GlobalConfigurationCategoryConfiguratorTest {

    @Test
    @SuppressWarnings("unused")
    public void shouldSkipUnknownGlobalConfigurationAndReportWarning(JenkinsConfiguredWithCodeRule j) throws Exception {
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

        assertEquals(url, JenkinsLocationConfiguration.get().getUrl());

        List<ObsoleteConfigurationMonitor.Error> errors =
                ObsoleteConfigurationMonitor.get().getErrors();

        assertEquals(1, errors.size());
        assertTrue(errors.getFirst().message.contains("removedPluginConfiguration"));
        assertTrue(errors.getFirst().message.contains("unclassified"));
        assertNotNull(errors.getFirst().source);
    }

    @Test
    @SuppressWarnings("unused")
    public void shouldRejectUnknownGlobalConfigurationWhenUnknownRejectEnabled(JenkinsConfiguredWithCodeRule j) {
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
    @SuppressWarnings("unused")
    public void shouldStillRejectInvalidNestedAttributesOfKnownConfiguration(JenkinsConfiguredWithCodeRule j) {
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
    @SuppressWarnings("unused")
    public void shouldReportMultipleUnknownGlobalConfigurations(JenkinsConfiguredWithCodeRule j) throws Exception {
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
    @SuppressWarnings("unused")
    public void shouldDeduplicateWarningsDuringValidationAndApplication(JenkinsConfiguredWithCodeRule j)
            throws Exception {
        String yaml = """
                configuration-as-code:
                  unknown: warn

                unclassified:
                  removedPluginConfiguration:
                    enabled: true
                """;

        configureWithYaml(yaml);

        assertEquals(1, ObsoleteConfigurationMonitor.get().getErrors().size());
    }

    @Test
    @SuppressWarnings("unused")
    public void shouldAcceptSecondarySymbolAsKnownConfigurationName(JenkinsConfiguredWithCodeRule j) throws Exception {
        String yaml = """
            configuration-as-code:
              unknown: warn

            unclassified:
              aliasGlobalSecondary:
                value: configured-through-alias
            """;

        configureWithYaml(yaml);

        assertEquals("configured-through-alias", AliasGlobalConfiguration.get().getValue());

        List<ObsoleteConfigurationMonitor.Error> errors =
                ObsoleteConfigurationMonitor.get().getErrors();
        assertEquals(1, errors.size());
        assertTrue(errors.getFirst().message.contains("is an obsolete attribute name"));
        assertFalse(errors.getFirst().message.contains("Skipping stale configuration"));
    }

    @Test
    @SuppressWarnings("unused")
    public void shouldMatchKnownConfigurationNameCaseInsensitively(JenkinsConfiguredWithCodeRule j) throws Exception {
        String yaml = """
                configuration-as-code:
                  unknown: warn

                unclassified:
                  ALIASGLOBALPRIMARY:
                    value: configured-with-different-case
                """;

        configureWithYaml(yaml);

        assertEquals(
                "configured-with-different-case", AliasGlobalConfiguration.get().getValue());
        assertTrue(ObsoleteConfigurationMonitor.get().getErrors().isEmpty());
    }

    @Test
    @SuppressWarnings("unused")
    public void shouldClearPreviousWarningsOnNextConfiguration(JenkinsConfiguredWithCodeRule j) throws Exception {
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

    @Test
    @SuppressWarnings("unused")
    public void shouldPreservePreviousWarningsWhenValidationFails(JenkinsConfiguredWithCodeRule j) throws Exception {
        String validYaml = """
            configuration-as-code:
              unknown: warn

            unclassified:
              removedPluginConfiguration:
                enabled: true
            """;

        configureWithYaml(validYaml);

        List<ObsoleteConfigurationMonitor.Error> previousErrors =
                ObsoleteConfigurationMonitor.get().getErrors();

        assertEquals(1, previousErrors.size());

        String invalidYaml = """
            configuration-as-code:
              unknown: reject

            unclassified:
              location:
                unexpectedAttribute: true
            """;

        assertThrows(UnknownAttributesException.class, () -> configureWithYaml(invalidYaml));

        List<ObsoleteConfigurationMonitor.Error> currentErrors =
                ObsoleteConfigurationMonitor.get().getErrors();

        assertEquals(1, currentErrors.size());
        assertEquals(previousErrors.getFirst().message, currentErrors.getFirst().message);
        assertEquals(previousErrors.getFirst().source, currentErrors.getFirst().source);
    }

    @Test
    @SuppressWarnings("unused")
    public void shouldSkipNullValuedUnknownGlobalConfigurationAndReportWarning(JenkinsConfiguredWithCodeRule j)
            throws Exception {
        String yaml = """
            configuration-as-code:
              unknown: warn

            unclassified:
              removedPluginConfiguration: null
            """;

        configureWithYaml(yaml);

        List<ObsoleteConfigurationMonitor.Error> errors =
                ObsoleteConfigurationMonitor.get().getErrors();

        assertEquals(1, errors.size());
        assertTrue(errors.getFirst().message.contains("removedPluginConfiguration"));
        assertTrue(errors.getFirst().message.contains("unclassified"));
        assertNotNull(errors.getFirst().source);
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

    @Extension
    @Symbol({"aliasGlobalPrimary", "aliasGlobalSecondary", "aliasGlobalTertiary"})
    public static class AliasGlobalConfiguration extends GlobalConfiguration {
        private String value;

        public static AliasGlobalConfiguration get() {
            return all().get(AliasGlobalConfiguration.class);
        }

        public String getValue() {
            return value;
        }

        @DataBoundSetter
        public void setValue(String value) {
            this.value = value;
        }
    }
}
