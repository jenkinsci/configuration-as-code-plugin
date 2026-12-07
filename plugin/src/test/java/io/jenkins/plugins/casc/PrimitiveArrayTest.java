package io.jenkins.plugins.casc;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.instanceOf;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import io.jenkins.plugins.casc.model.CNode;
import io.jenkins.plugins.casc.model.Mapping;
import io.jenkins.plugins.casc.model.Scalar;
import io.jenkins.plugins.casc.model.Sequence;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

@WithJenkins
class PrimitiveArrayTest {

    public static class PortsHolder {
        private int[] ports;
        private boolean[] flags;

        @DataBoundConstructor
        public PortsHolder() {}

        public int[] getPorts() {
            return ports;
        }

        @DataBoundSetter
        public void setPorts(int[] ports) {
            this.ports = ports;
        }

        public boolean[] getFlags() {
            return flags;
        }

        @DataBoundSetter
        public void setFlags(boolean[] flags) {
            this.flags = flags;
        }
    }

    @Test
    void exportsPrimitiveArraysAsSequences(JenkinsRule j) throws Exception {
        PortsHolder holder = new PortsHolder();
        holder.setPorts(new int[] {8080, 50000});
        holder.setFlags(new boolean[] {true, false});

        Mapping mapping = describe(holder);

        assertThat(values(mapping.get("ports")), contains("8080", "50000"));
        assertThat(values(mapping.get("flags")), contains("true", "false"));
    }

    @Test
    void exportsAnEmptyPrimitiveArray(JenkinsRule j) throws Exception {
        PortsHolder holder = new PortsHolder();
        holder.setPorts(new int[0]);

        Mapping mapping = describe(holder);

        assertThat(values(mapping.get("ports")), empty());
    }

    @Test
    void configuresPrimitiveArraysFromYaml(JenkinsRule j) throws Exception {
        Sequence ports = new Sequence();
        ports.add(new Scalar("8080"));
        ports.add(new Scalar("50000"));
        Sequence flags = new Sequence();
        flags.add(new Scalar("true"));
        flags.add(new Scalar("false"));
        Mapping config = new Mapping();
        config.put("ports", ports);
        config.put("flags", flags);

        ConfigurationContext context = new ConfigurationContext(ConfiguratorRegistry.get());
        Configurator<PortsHolder> configurator = context.lookupOrFail(PortsHolder.class);
        PortsHolder holder = configurator.configure(config, context);

        assertArrayEquals(new int[] {8080, 50000}, holder.getPorts());
        assertArrayEquals(new boolean[] {true, false}, holder.getFlags());
    }

    private static Mapping describe(PortsHolder holder) throws Exception {
        ConfigurationContext context = new ConfigurationContext(ConfiguratorRegistry.get());
        Configurator<PortsHolder> configurator = context.lookupOrFail(PortsHolder.class);
        return configurator.describe(holder, context).asMapping();
    }

    private static java.util.List<String> values(CNode node) throws Exception {
        assertThat(String.valueOf(node), node, instanceOf(Sequence.class));
        return ((Sequence) node)
                .stream()
                        .map(n -> {
                            try {
                                return n.asScalar().getValue();
                            } catch (Exception e) {
                                throw new AssertionError(e);
                            }
                        })
                        .collect(Collectors.toList());
    }
}
