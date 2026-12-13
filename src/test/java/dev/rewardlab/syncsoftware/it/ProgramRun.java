package dev.rewardlab.syncsoftware.it;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The program as a real process: {@code java -cp ... Main config.yaml}. The test kills it with SIGKILL
 * or stops it with SIGTERM. The JaCoCo agent of the test JVM, when there is one, also runs in the child.
 */
public final class ProgramRun implements AutoCloseable {

    private final Path directory;
    private final Path configFile;
    private final Path logFile;
    private Process process;

    public ProgramRun(Path directory, String yaml) throws IOException {
        this.directory = directory;
        Files.createDirectories(directory);
        this.configFile = directory.resolve("config.yaml");
        this.logFile = directory.resolve("program.log");
        Files.writeString(configFile, yaml);
    }

    public Path statsFile() {
        return directory.resolve("stats.json");
    }

    /** Starts the program. The statistics file of an earlier run is removed, so that {@link #ready()} means this run. */
    public void start() throws IOException {
        Files.deleteIfExists(statsFile());
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(jacocoArguments());
        command.add("-cp");
        command.add(System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")));
        command.add("dev.rewardlab.syncsoftware.Main");
        command.add(configFile.toString());
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(Path.of("").toAbsolutePath().toFile());
        builder.redirectErrorStream(true);
        builder.redirectOutput(logFile.toFile());
        process = builder.start();
    }

    /** True when this run has written its statistics file, which happens after the signal handlers are installed. */
    public boolean ready() {
        return Files.exists(statsFile());
    }

    public boolean alive() {
        return process != null && process.isAlive();
    }

    /** SIGKILL: the program gets no chance to clean up. */
    public void kill() throws InterruptedException {
        if (process != null) {
            process.destroyForcibly();
            process.waitFor(10, TimeUnit.SECONDS);
        }
    }

    /** SIGTERM. Returns the exit code, or -1 when the program did not stop in time. */
    public int terminate(Duration limit) throws InterruptedException {
        process.destroy();
        return process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS) ? process.exitValue() : -1;
    }

    /** Waits for the program to exit by itself and returns its exit code. */
    public int awaitExit(Duration limit) throws InterruptedException {
        return process.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS) ? process.exitValue() : -1;
    }

    public String log() throws IOException {
        return Files.exists(logFile) ? Files.readString(logFile) : "";
    }

    @Override
    public void close() throws InterruptedException {
        if (alive()) {
            kill();
        }
    }

    private static List<String> jacocoArguments() {
        List<String> arguments = new ArrayList<>();
        for (String argument : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (argument.startsWith("-javaagent:") && argument.contains("jacoco")) {
                arguments.add(argument);
            }
        }
        return arguments;
    }
}
