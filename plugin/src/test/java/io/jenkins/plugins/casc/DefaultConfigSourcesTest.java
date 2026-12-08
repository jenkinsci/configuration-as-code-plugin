package io.jenkins.plugins.casc;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/**
 * Tests the default configuration sources used when neither {@code CASC_JENKINS_CONFIG} nor
 * {@code casc.jenkins.config} is set: the {@code $JENKINS_HOME/jenkins.yaml} file, and the
 * {@code $JENKINS_HOME/jenkins.yaml.d} directory that replaces it when the file is absent.
 */
@WithJenkins
class DefaultConfigSourcesTest {

    private static Path home(JenkinsRule j) {
        return j.jenkins.getRootDir().toPath();
    }

    private static List<String> loadDefaultSources(JenkinsRule j) throws Exception {
        ConfigurationAsCode.get().configure();
        return ConfigurationAsCode.get().getSources();
    }

    @Test
    void defaultFileIsUsedAndPreferredOverDefaultDirectory(JenkinsRule j) throws Exception {
        Files.writeString(
                home(j).resolve(ConfigurationAsCode.DEFAULT_JENKINS_YAML_PATH), "jenkins:\n  systemMessage: file\n");
        Path directory = Files.createDirectory(home(j).resolve(ConfigurationAsCode.DEFAULT_JENKINS_YAML_DIRECTORY));
        Files.writeString(directory.resolve("extra.yaml"), "jenkins:\n  quietPeriod: 7\n");

        List<String> sources = loadDefaultSources(j);

        assertThat(sources, contains(endsWith(ConfigurationAsCode.DEFAULT_JENKINS_YAML_PATH)));
        assertThat(j.jenkins.getSystemMessage(), is("file"));
        assertThat(j.jenkins.getQuietPeriod(), is(5));
    }

    @Test
    void defaultDirectoryIsUsedWhenDefaultFileIsMissing(JenkinsRule j) throws Exception {
        Path directory = Files.createDirectory(home(j).resolve(ConfigurationAsCode.DEFAULT_JENKINS_YAML_DIRECTORY));
        Files.writeString(directory.resolve("a.yaml"), "jenkins:\n  systemMessage: directory\n");

        loadDefaultSources(j);

        assertThat(j.jenkins.getSystemMessage(), is("directory"));
    }

    @Test
    void defaultDirectoryIsScannedRecursivelyForYamlFiles(JenkinsRule j) throws Exception {
        Path directory = Files.createDirectory(home(j).resolve(ConfigurationAsCode.DEFAULT_JENKINS_YAML_DIRECTORY));
        Path nested = Files.createDirectory(directory.resolve("nested"));
        Files.writeString(directory.resolve("a.yaml"), "jenkins:\n  systemMessage: a\n");
        Files.writeString(nested.resolve("b.yml"), "jenkins:\n  quietPeriod: 9\n");

        loadDefaultSources(j);

        assertThat(j.jenkins.getSystemMessage(), is("a"));
        assertThat(j.jenkins.getQuietPeriod(), is(9));
    }

    @Test
    void missingDefaultSourcesLeaveTheConfigurationEmpty(JenkinsRule j) throws Exception {
        assertThat(loadDefaultSources(j), is(empty()));
    }

    @Test
    void defaultDirectoryIsIgnoredWhenAnExplicitSourceIsConfigured(JenkinsRule j) throws Exception {
        Path explicit = Files.createFile(home(j).resolve("explicit.yaml"));
        Files.writeString(explicit, "jenkins:\n  systemMessage: explicit\n");
        Path directory = Files.createDirectory(home(j).resolve(ConfigurationAsCode.DEFAULT_JENKINS_YAML_DIRECTORY));
        Files.writeString(directory.resolve("a.yaml"), "jenkins:\n  systemMessage: directory\n");

        System.setProperty(ConfigurationAsCode.CASC_JENKINS_CONFIG_PROPERTY, explicit.toString());
        try {
            loadDefaultSources(j);
        } finally {
            System.clearProperty(ConfigurationAsCode.CASC_JENKINS_CONFIG_PROPERTY);
        }

        assertThat(ConfigurationAsCode.get().getSources(), contains(endsWith("explicit.yaml")));
        assertThat(j.jenkins.getSystemMessage(), is("explicit"));
    }

    @Test
    void existingEmptyDefaultDirectoryIsUsedWithoutFailing(JenkinsRule j) throws Exception {
        Path directory = Files.createDirectory(home(j).resolve(ConfigurationAsCode.DEFAULT_JENKINS_YAML_DIRECTORY));

        List<String> sources = loadDefaultSources(j);

        assertThat(sources, contains(endsWith(directory.getFileName().toString())));
        assertThat(j.jenkins.getSystemMessage(), is(nullValue()));
    }
}
