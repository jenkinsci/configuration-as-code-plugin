package io.jenkins.plugins.casc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class HtmlHelpStreamTest {

    /** Loaded through {@link TrackingLoader}, so that its help resource comes from a URL we control. */
    public static class HelpTarget {}

    @Test
    void closesTheHelpStreamAfterReadingIt(JenkinsRule j) throws Exception {
        AtomicBoolean closed = new AtomicBoolean();
        TrackingLoader loader = new TrackingLoader(closed);
        Class<?> type = loader.loadClass(HelpTarget.class.getName());

        String help = ConfigurationAsCode.get().getHtmlHelp(type, "attribute");

        assertEquals("<p>Help</p>", help);
        assertTrue(closed.get(), "the help resource stream was not closed");
    }

    private static final class TrackingLoader extends ClassLoader {
        private final AtomicBoolean closed;

        TrackingLoader(AtomicBoolean closed) {
            super(HtmlHelpStreamTest.class.getClassLoader());
            this.closed = closed;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.equals(HelpTarget.class.getName())) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }
                try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    byte[] bytes = in.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }

        @Override
        public URL getResource(String name) {
            if (!name.endsWith("help-attribute.html")) {
                return super.getResource(name);
            }
            try {
                return new URL(null, "tracking:" + name, new URLStreamHandler() {
                    @Override
                    protected URLConnection openConnection(URL url) {
                        return new URLConnection(url) {
                            @Override
                            public void connect() {}

                            @Override
                            public InputStream getInputStream() {
                                return new ByteArrayInputStream("<p>Help</p>".getBytes(StandardCharsets.UTF_8)) {
                                    @Override
                                    public void close() throws IOException {
                                        closed.set(true);
                                        super.close();
                                    }
                                };
                            }
                        };
                    }
                });
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
