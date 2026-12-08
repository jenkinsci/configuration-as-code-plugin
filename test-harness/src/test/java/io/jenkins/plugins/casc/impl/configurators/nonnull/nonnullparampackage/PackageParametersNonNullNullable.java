package io.jenkins.plugins.casc.impl.configurators.nonnull.nonnullparampackage;

import hudson.util.Secret;
import javax.annotation.Nullable;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * Checks the behaviour of {@link io.jenkins.plugins.casc.impl.configurators.DataBoundConfigurator} with a
 * {@link Nullable} {@link Secret} when using package-level {@link javax.annotation.ParametersAreNonnullByDefault}
 * annotations.
 */
public class PackageParametersNonNullNullable {
    private Secret secret;

    @DataBoundConstructor
    public PackageParametersNonNullNullable(@Nullable Secret secret) {
        this.secret = secret;
    }

    public Secret getSecret() {
        return secret;
    }
}
