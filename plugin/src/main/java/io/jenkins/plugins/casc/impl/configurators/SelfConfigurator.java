package io.jenkins.plugins.casc.impl.configurators;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import io.jenkins.plugins.casc.BaseConfigurator;
import io.jenkins.plugins.casc.ConfigurationContext;
import io.jenkins.plugins.casc.ConfiguratorException;
import io.jenkins.plugins.casc.RootElementConfigurator;
import io.jenkins.plugins.casc.UnknownAttributesException;
import io.jenkins.plugins.casc.model.CNode;
import io.jenkins.plugins.casc.model.Mapping;
import java.util.List;
import java.util.function.Consumer;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

/**
 * @author <a href="mailto:nicolas.deloof@gmail.com">Nicolas De Loof</a>
 */
@Extension(ordinal = Double.MAX_VALUE)
@Restricted(NoExternalUse.class)
public class SelfConfigurator extends BaseConfigurator<ConfigurationContext>
        implements RootElementConfigurator<ConfigurationContext> {

    @NonNull
    @Override
    public String getName() {
        return "configuration-as-code";
    }

    @Override
    public Class<ConfigurationContext> getTarget() {
        return ConfigurationContext.class;
    }

    @Override
    public ConfigurationContext getTargetComponent(ConfigurationContext context) {
        return context;
    }

    @Override
    protected ConfigurationContext instance(Mapping mapping, ConfigurationContext context) {
        return context;
    }

    protected void configure(
            Mapping config, ConfigurationContext instance, boolean dryrun, ConfigurationContext context)
            throws ConfiguratorException {
        // ConfigurationContext has to be configured _even_ for dry-run as it determine CasC behaviour
        CNode decryption = removeIgnoreCase(config, "decryption");
        super.configure(config, instance, false, context);
        if (decryption != null) {
            Mapping dm = decryption.asMapping();
            CNode jwe = removeIgnoreCase(dm, "jwe");
            CNode pkcs7 = removeIgnoreCase(dm, "pkcs7");

            if (jwe == null && pkcs7 == null) {
                throw ConfiguratorException.from(
                        decryption, "At least one decryption engine must be configured: 'jwe' or 'pkcs7'.");
            }
            instance.setDecryption(new ConfigurationContext.DecryptionConfiguration());

            if (jwe != null) {
                configureJwe(jwe, instance, context);
            }

            if (pkcs7 != null) {
                // Configure the PKCS#7/CMS EnvelopedData decryption engine.
                configurePkcs7(pkcs7, instance, context);
            }

            if (!dm.isEmpty()) {
                String invalid = String.join(",", dm.keySet());
                String message = "Invalid decryption configuration elements: " + invalid;
                if (instance.getUnknown() == ConfigurationContext.Unknown.reject) {
                    throw new UnknownAttributesException(this, message, message, invalid, List.of("jwe", "pkcs7"));
                }
                context.warning(decryption, message);
            }
        }
    }

    @CheckForNull
    @Override
    public CNode describe(ConfigurationContext instance, ConfigurationContext context) throws Exception {
        Mapping mapping = new Mapping();
        mapping.put("version", instance.getVersion().value());
        mapping.put("deprecated", instance.getDeprecated().name());
        mapping.put("restricted", instance.getRestricted().name());
        mapping.put("unknown", instance.getUnknown().name());
        return mapping;
    }

    private CNode removeIgnoreCase(Mapping mapping, String name) {
        for (String key : mapping.keySet()) {
            if (name.equalsIgnoreCase(key)) {
                return mapping.remove(key);
            }
        }
        return null;
    }

    private void configureJwe(CNode node, ConfigurationContext instance, ConfigurationContext context)
            throws ConfiguratorException {
        configureDecryptionEngine(
                node,
                instance,
                context,
                "jwe",
                instance.getDecryption()::setJwe,
                ConfigurationContext.JweConfiguration::new);
    }

    private void configurePkcs7(CNode node, ConfigurationContext instance, ConfigurationContext context)
            throws ConfiguratorException {
        configureDecryptionEngine(
                node,
                instance,
                context,
                "pkcs7",
                instance.getDecryption()::setPkcs7,
                ConfigurationContext.Pkcs7Configuration::new);
    }

    private <T> void configureDecryptionEngine(
            CNode node,
            ConfigurationContext instance,
            ConfigurationContext context,
            String engine,
            Consumer<T> configurationSetter,
            java.util.function.Function<String, T> configurationFactory)
            throws ConfiguratorException {

        Mapping mapping = node.asMapping();
        CNode keyFile = removeIgnoreCase(mapping, "keyFile");

        if (keyFile == null) {
            throw ConfiguratorException.from(
                    node, "Missing required configuration: 'decryption." + engine + ".keyFile'.");
        }

        try {
            String resolved =
                    context.getSecretSourceResolver().resolve(keyFile.asScalar().toString());

            if (context.isSecretResolutionEnabled() || !resolved.contains("${")) {
                configurationSetter.accept(configurationFactory.apply(resolved));
            }
        } catch (IllegalArgumentException e) {
            throw ConfiguratorException.from(keyFile, e.getMessage());
        }

        validateRemainingAttributes(mapping, node, engine, context, instance);
    }

    private void validateRemainingAttributes(
            Mapping mapping, CNode node, String engine, ConfigurationContext context, ConfigurationContext instance)
            throws ConfiguratorException {

        if (mapping.isEmpty()) {
            return;
        }

        String invalid = String.join(",", mapping.keySet());
        String message = "Invalid " + engine + " decryption configuration elements: " + invalid;

        if (instance.getUnknown() == ConfigurationContext.Unknown.reject) {
            throw new UnknownAttributesException(this, message, message, invalid, List.of("keyFile"));
        }

        context.warning(node, message);
    }
}
