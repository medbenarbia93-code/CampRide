package tn.esprit.campride.testsupport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Runs dev/DevEnvironment.java as a developer does, with the JDK that runs the tests. */
public final class DevTool {

    public static final Path MODULE = Path.of("").toAbsolutePath();

    /** What the tool wrote to its two outputs, and how it ended. */
    public record Result(int exit, String out, String err) {
    }

    private DevTool() {
    }

    /** From Backend/user-service, with these variables of the environment, and no other credential. */
    public static Result run(Map<String, String> environment, String... arguments) {
        return run(MODULE, MODULE.resolve("dev/DevEnvironment.java"), environment, arguments);
    }

    public static Result run(Path workingDirectory, Path script, Map<String, String> environment,
                             String... arguments) {
        List<String> command = new java.util.ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), script.toString()));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).directory(workingDirectory.toFile());
        builder.environment().keySet().removeIf(name -> name.startsWith("DEV_") || name.startsWith("KEYCLOAK_"));
        builder.environment().putAll(environment);
        try {
            Process process = builder.start();
            if (!process.waitFor(90, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("The development tool did not finish");
            }
            return new Result(process.exitValue(),
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8),
                    new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
