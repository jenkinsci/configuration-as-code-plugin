package io.jenkins.plugins.casc.yaml;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.ConfiguratorException;
import io.jenkins.plugins.casc.ConfiguratorRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class UnknownMergeStrategyTest {

    @Test
    void unknownMergeStrategyIsAConfigurationError(JenkinsRule j) {
        ConfigurationContext context = new ConfigurationContext(ConfiguratorRegistry.get(), "overide");
        List<YamlSource> sources = List.of(
                YamlSource.of(getClass().getResource("normal.yml").toExternalForm()),
                YamlSource.of(getClass().getResource("overwrite.yml").toExternalForm()));

        ConfiguratorException e = assertThrows(ConfiguratorException.class, () -> YamlUtils.merge(sources, context));

        assertThat(e.getMessage(), containsString("Unknown merge strategy 'overide'"));
        assertThat(e.getMessage(), containsString("errorOnConflict, override"));
    }
}
