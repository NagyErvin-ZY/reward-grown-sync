package dev.rewardlab.syncsoftware.verifier;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** One process of the program under test. */
public final class Software {

    private static final Set<Process> LIVE = ConcurrentHashMap.newKeySet();
    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (Process p : LIVE) p.destroyForcibly();
        }, "software-reaper"));
    }

    private final String classpath;
    private final Path workDir;
    private final Path config;
    private final Path log;
    private final Process process;

    private Software(String classpath, Path workDir, Path config) throws IOException {
        this.classpath = classpath;
        this.workDir = workDir;
        this.config = config;
        this.log = workDir.resolve("out.log");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        ProcessBuilder pb = new ProcessBuilder(java, "-Xmx256m", "-cp", classpath,
                "dev.rewardlab.syncsoftware.Main", config.toString());
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        pb.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
        this.process = pb.start();
        LIVE.add(process);
        process.onExit().thenRun(() -> LIVE.remove(process));
    }

    public static Software start(String softwareClasspath, Path workDir, String yamlText) throws Exception {
        Path dir = workDir.toAbsolutePath();
        Files.createDirectories(dir);
        Path cfg = dir.resolve("config.yaml");
        Files.writeString(cfg, yamlText, StandardCharsets.UTF_8);
        return new Software(softwareClasspath, dir, cfg);
    }

    /** Starts a new process with the same classpath, work directory and config file. The old process is not touched. */
    public Software restart() throws Exception {
        return new Software(classpath, workDir, config);
    }

    public void kill9() {
        process.destroyForcibly();
        boolean interrupted = false;
        while (process.isAlive()) {
            try { process.waitFor(); }
            catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    public Integer term(Duration max) {
        if (!process.isAlive()) return process.exitValue();
        process.destroy();   // SIGTERM on Unix
        Integer code = waitExit(max);
        if (code == null) kill9();
        return code;
    }

    public Integer waitExit(Duration max) {
        try {
            if (process.waitFor(Math.max(0, max.toMillis()), TimeUnit.MILLISECONDS)) return process.exitValue();
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return process.isAlive() ? null : process.exitValue();
        }
    }

    public boolean alive() { return process.isAlive(); }

    public String output() {
        try (RandomAccessFile f = new RandomAccessFile(log.toFile(), "r")) {
            long len = f.length();
            int n = (int) Math.min(len, 6000L * 4);
            byte[] b = new byte[n];
            f.seek(len - n);
            f.readFully(b);
            String s = new String(b, StandardCharsets.UTF_8);
            return s.length() > 6000 ? s.substring(s.length() - 6000) : s;
        } catch (IOException e) {
            return "";
        }
    }

    public Path workDir() { return workDir; }

    public long pid() { return process.pid(); }
}
