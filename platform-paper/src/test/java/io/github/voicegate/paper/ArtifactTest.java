package io.github.voicegate.paper;

import org.junit.jupiter.api.Test;

import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The jar that owners install: other plugins ship bStats too, so ours must sit under our own package, with its license. */
class ArtifactTest {
    @Test void bundledLibrariesAreRelocatedAndLicensed() throws Exception {
        try (JarFile jar = new JarFile(System.getProperty("voicegate.artifact"))) {
            for (String entry : new String[] {"plugin.yml", "config.yml", "META-INF/LICENSE", "META-INF/licenses/bStats.txt",
                    "io/github/voicegate/internal/bstats/bukkit/Metrics.class"}) {
                assertNotNull(jar.getEntry(entry), entry);
            }
            assertTrue(jar.stream().noneMatch(entry -> entry.getName().startsWith("org/")));
        }
    }
}
