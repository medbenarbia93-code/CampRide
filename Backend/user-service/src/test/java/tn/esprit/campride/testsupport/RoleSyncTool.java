package tn.esprit.campride.testsupport;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Runs tools/role-sync/RoleSync.java as an operator does (a child JDK 17 with Jackson and the MySQL driver on the class
 * path), and, for the tests of the comparison itself, compiles it once and calls its pure functions.
 */
public final class RoleSyncTool {

    public static final Path SOURCE = DevTool.MODULE.resolve("tools/role-sync/RoleSync.java");
    public static final Path PROVISIONER = DevTool.MODULE.resolve("tools/role-sync/ProvisionWriter.java");

    private static Class<?> loaded;

    private RoleSyncTool() {
    }

    /** Only what the tool needs: the jars of Jackson and of the MySQL driver already in the service's pom. */
    public static String classpath() {
        String all = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        return Stream.of(all.split(File.pathSeparator))
                .filter(jar -> jar.matches(".*/(jackson-(core|databind|annotations)|mysql-connector-j)-[^/]*\\.jar"))
                .collect(Collectors.joining(File.pathSeparator));
    }

    public static DevTool.Result run(Map<String, String> environment, String... arguments) {
        return run(SOURCE, environment, arguments);
    }

    /** The development-only provisioning of the writer (it takes PROVISION_KC_* variables, never ROLESYNC_*). */
    public static DevTool.Result provision(Map<String, String> environment, String... arguments) {
        return run(PROVISIONER, environment, arguments);
    }

    private static DevTool.Result run(Path source, Map<String, String> environment, String... arguments) {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", classpath(),
                source.toString()));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).directory(DevTool.MODULE.toFile());
        builder.environment().keySet().removeIf(name -> name.startsWith("ROLESYNC_") || name.startsWith("PROVISION_"));
        builder.environment().putAll(environment);
        try {
            Process process = builder.start();
            if (!process.waitFor(120, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("The synchronization tool did not finish");
            }
            return new DevTool.Result(process.exitValue(),
                    new String(process.getInputStream().readAllBytes()), new String(process.getErrorStream().readAllBytes()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static synchronized Class<?> tool() throws Exception {
        if (loaded == null) {
            Path classes = Files.createTempDirectory("rolesync-classes");
            classes.toFile().deleteOnExit();
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            int status = compiler.run(null, null, null, "-d", classes.toString(), "-cp", classpath(), SOURCE.toString());
            if (status != 0) {
                throw new IllegalStateException("RoleSync.java does not compile");
            }
            loaded = new URLClassLoader(new URL[] {classes.toUri().toURL()}, RoleSyncTool.class.getClassLoader())
                    .loadClass("RoleSync");
        }
        return loaded;
    }

    /** The comparison: a snapshot (JSON) in, a plan (JSON) out. No server involved. */
    public static String evaluate(String snapshotJson) {
        try {
            return (String) tool().getMethod("evaluate", String.class).invoke(null, snapshotJson);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The code of the refusal, or null when the privileges are accepted. */
    public static String grantsRefusal(List<String> grants, String database) {
        try {
            Method method = tool().getDeclaredMethod("checkGrants", List.class, String.class);
            method.setAccessible(true);
            method.invoke(null, grants, database);
            return null;
        } catch (InvocationTargetException e) {
            try {
                java.lang.reflect.Field code = e.getCause().getClass().getDeclaredField("code");
                code.setAccessible(true);
                return (String) code.get(e.getCause());
            } catch (ReflectiveOperationException inner) {
                throw new IllegalStateException(e.getCause());
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A nested type of the tool (for example {@code RoleSync$Writer}), for tests of the units that have no command. */
    public static Class<?> type(String name) {
        try {
            return tool().getClassLoader().loadClass(name);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The fingerprint the tool puts on a plan (the plan without its own fingerprint), to craft plans in tests. */
    public static String fingerprint(com.fasterxml.jackson.databind.node.ObjectNode plan) {
        try {
            Method method = tool().getDeclaredMethod("fingerprint", com.fasterxml.jackson.databind.node.ObjectNode.class);
            method.setAccessible(true);
            return (String) method.invoke(null, plan);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
