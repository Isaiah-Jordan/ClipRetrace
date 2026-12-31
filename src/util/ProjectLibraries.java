package util;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

/** Swing and JDBC normally use the classpath supplied by VS Code, build.sh or jpackage. */
public final class ProjectLibraries {
    private static ClassLoader loader = ProjectLibraries.class.getClassLoader();

    private ProjectLibraries() {}

    /** Run before Swing starts so directory access stays off the event thread. */
    public static void configureSourceLaunch() {
        String source = System.getProperty("jdk.launcher.sourcefile");
        if (source == null) {
            return;
        }

        // "java src/Main.java" compiles sibling sources, but ignores the project's lib directory.
        // Resolve libraries relative to Main.java, independent of the terminal's working directory.
        Path lib = Path.of(source).toAbsolutePath().getParent().resolve("../lib").normalize();
        try (var files = Files.newDirectoryStream(lib, "{flatlaf,sqlite-jdbc}-*.jar")) {
            var jars = new ArrayList<URL>();
            for (Path jar : files) {
                jars.add(jar.toUri().toURL());
            }
            loader = new URLClassLoader(jars.toArray(URL[]::new), loader);
        } catch (IOException unavailable) {
            // Explicit -cp launches can still supply both libraries.
        }
    }

    public static <T> T create(String name, Class<T> type) throws ReflectiveOperationException {
        return Class.forName(name, true, loader).asSubclass(type).getConstructor().newInstance();
    }
}
