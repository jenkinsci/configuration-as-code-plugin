package io.jenkins.plugins.casc.impl.configurators;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.jenkins.plugins.casc.ConfigurationAsCode;
import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.ConfiguratorException;
import io.jenkins.plugins.casc.ConfiguratorRegistry;
import io.jenkins.plugins.casc.UnknownAttributesException;
import io.jenkins.plugins.casc.misc.ConfiguredWithCode;
import io.jenkins.plugins.casc.misc.JenkinsConfiguredWithCodeRule;
import io.jenkins.plugins.casc.misc.junit.jupiter.WithJenkinsConfiguredWithCode;
import io.jenkins.plugins.casc.model.CNode;
import io.jenkins.plugins.casc.model.Mapping;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * @author <a href="mailto:nicolas.deloof@gmail.com">Nicolas De Loof</a>
 */
@WithJenkinsConfiguredWithCode
class SelfConfiguratorTest {

    @Test
    @ConfiguredWithCode(value = "SelfConfiguratorTest.yml")
    void self_configure(JenkinsConfiguredWithCodeRule j) {
        assertThat(j.jenkins.getRawBuildsDir(), is("/tmp"));
    }

    @Test
    @ConfiguredWithCode(value = "SelfConfiguratorRestrictedTest.yml", expected = ConfiguratorException.class)
    void self_configure_restricted(JenkinsConfiguredWithCodeRule j) {
        // expected to throw Configurator Exception
        assertThat(j.jenkins.getRawBuildsDir(), is(not("/tmp")));
    }

    @Test
    @SuppressWarnings("unused")
    void export_configuration_as_code_defaults(JenkinsConfiguredWithCodeRule j) throws Exception {
        ConfigurationContext context = new ConfigurationContext(null);
        SelfConfigurator configurator = new SelfConfigurator();

        CNode node = configurator.describe(context, context);

        assertThat(node, is(notNullValue()));
        Mapping mapping = node.asMapping();

        assertThat(mapping.getScalarValue("version"), is("1"));
        assertThat(mapping.getScalarValue("deprecated"), is("reject"));
        assertThat(mapping.getScalarValue("restricted"), is("reject"));
        assertThat(mapping.getScalarValue("unknown"), is("reject"));
    }

    @Test
    @SuppressWarnings("unused")
    void export_pipeline_contains_configuration_as_code(JenkinsConfiguredWithCodeRule j) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        ConfigurationAsCode.get().export(out);
        String exportedYaml = out.toString(StandardCharsets.UTF_8);

        assertThat(exportedYaml, containsString("configuration-as-code:"));
        assertThat(exportedYaml, containsString("version: \"1\""));
        assertThat(exportedYaml, containsString("deprecated: \"reject\""));
        assertThat(exportedYaml, containsString("restricted: \"reject\""));
        assertThat(exportedYaml, containsString("unknown: \"reject\""));
    }

    @Test
    @SuppressWarnings("unused")
    void configure_pkcs7_decryption(JenkinsConfiguredWithCodeRule j) {
        ConfigurationContext context = new ConfigurationContext(ConfiguratorRegistry.get());
        SelfConfigurator configurator = new SelfConfigurator();
        String keyFile = new File("private-key.pem").getAbsolutePath();

        Mapping pkcs7 = new Mapping();
        pkcs7.put("keyFile", keyFile);

        Mapping decryption = new Mapping();
        decryption.put("pkcs7", pkcs7);

        Mapping config = new Mapping();
        config.put("decryption", decryption);

        configurator.configure(config, context, false, context);

        assertThat(context.getDecryption(), is(notNullValue()));
        assertThat(context.getDecryption().getPkcs7(), is(notNullValue()));
        assertThat(context.getDecryption().getPkcs7().getKeyFile(), is(keyFile));
    }

    @Test
    @SuppressWarnings("unused")
    void configure_pkcs7_decryption_requires_key_file(JenkinsConfiguredWithCodeRule j) {
        ConfigurationContext context = new ConfigurationContext(ConfiguratorRegistry.get());
        SelfConfigurator configurator = new SelfConfigurator();

        Mapping decryption = new Mapping();
        decryption.put("pkcs7", new Mapping());

        Mapping config = new Mapping();
        config.put("decryption", decryption);

        ConfiguratorException exception = assertThrows(
                ConfiguratorException.class, () -> configurator.configure(config, context, false, context));

        assertThat(
                exception.getErrorMessage(),
                containsString("Missing required configuration: 'decryption.pkcs7.keyFile'"));
    }

    @Test
    @SuppressWarnings("unused")
    void configure_pkcs7_decryption_rejects_unknown_attribute(JenkinsConfiguredWithCodeRule j) {
        ConfigurationContext context = new ConfigurationContext(ConfiguratorRegistry.get());
        SelfConfigurator configurator = new SelfConfigurator();
        String keyFile = new File("private-key.pem").getAbsolutePath();

        Mapping pkcs7 = new Mapping();
        pkcs7.put("keyFile", keyFile);
        pkcs7.put("unexpected", "value");

        Mapping decryption = new Mapping();
        decryption.put("pkcs7", pkcs7);

        Mapping config = new Mapping();
        config.put("decryption", decryption);

        UnknownAttributesException exception = assertThrows(
                UnknownAttributesException.class, () -> configurator.configure(config, context, false, context));

        assertThat(
                exception.getMessage(), containsString("Invalid pkcs7 decryption configuration elements: unexpected"));
    }

    @Test
    @SuppressWarnings("unused")
    void configure_pkcs7_decryption_warns_on_unknown_attribute(JenkinsConfiguredWithCodeRule j) {
        ConfigurationContext context = new ConfigurationContext(ConfiguratorRegistry.get());
        SelfConfigurator configurator = new SelfConfigurator();
        String keyFile = new File("private-key.pem").getAbsolutePath();

        Mapping pkcs7 = new Mapping();
        pkcs7.put("keyFile", keyFile);
        pkcs7.put("unexpected", "value");

        Mapping decryption = new Mapping();
        decryption.put("pkcs7", pkcs7);

        Mapping config = new Mapping();
        config.put("unknown", "warn");
        config.put("decryption", decryption);

        configurator.configure(config, context, false, context);

        assertThat(context.getDecryption(), is(notNullValue()));
        assertThat(context.getDecryption().getPkcs7(), is(notNullValue()));
        assertThat(context.getDecryption().getPkcs7().getKeyFile(), is(keyFile));
    }
}
