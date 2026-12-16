package eu.exeris.e2e.boot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * One emitted application in a JVM of its own: its own kernel, its own configuration, its own event
 * engine and consumer group.
 *
 * <p>The configuration travels as JVM system properties, which the Community configuration provider
 * reads under the {@code exeris.} prefix. The class path is the application's class directories,
 * the e2e test classes (for {@link ServiceLauncher}) and the library path in the file named by
 * {@value #CLASSPATH_FILE_PROPERTY}. Readiness is observed on the wire, as {@link BootedApplication}
 * does: {@code GET /probe} answers {@code 200} once the lifecycle has published the composed router.
 * Standard output and error go to a log file.
 */
final class ServiceProcess implements AutoCloseable {

    /** The system property that names the file holding the libraries' class path. */
    static final String CLASSPATH_FILE_PROPERTY = "exeris.e2e.serviceClasspathFile";

    private static final Duration BOOT_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(90);
    private static final int LOG_TAIL_LINES = 60;

    private final String name;
    private final Process process;
    private final int port;
    private final Path log;

    private ServiceProcess(String name, Process process, int port, Path log) {
        this.name = name;
        this.process = process;
        this.port = port;
        this.log = log;
    }

    /**
     * Starts {@code applicationClass} in a new JVM against a fresh in-memory H2 database, and returns
     * once its composed router answers {@code GET /probe}.
     *
     * @param name             a label for messages and the log
     * @param applicationClass the {@code Application} subclass to run
     * @param classDirectories the application's class directories, first on the class path
     * @param properties       the {@code exeris.*} system properties of this service, by full name
     * @param log              the file the process writes its output to
     * @return the running service
     */
    static ServiceProcess start(String name, String applicationClass, List<Path> classDirectories,
                                Map<String, String> properties, Path log) {
        int port = reservePort();
        Map<String, String> all = new TreeMap<>(properties);
        all.put("exeris.http.mode", "SERVER");
        all.put("exeris.http.bindHost", RawHttp.LOOPBACK);
        all.put("exeris.http.port", Integer.toString(port));
        all.put("http.mode", "SERVER");
        all.put("http.bindHost", RawHttp.LOOPBACK);
        all.put("http.port", Integer.toString(port));
        all.put("exeris.persistence.jdbcUrl", BootedApplication.Database.h2().jdbcUrl());
        all.put("exeris.persistence.rlsEnabled", "false");
        all.put("exeris.persistence.runMigrations", "true");

        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-cp");
        command.add(classPath(classDirectories));
        all.forEach((key, value) -> command.add("-D" + key + "=" + value));
        command.add(ServiceLauncher.class.getName());
        command.add(applicationClass);

        try {
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(log.toFile())
                    .start();
            ServiceProcess service = new ServiceProcess(name, process, port, log);
            try {
                service.awaitComposed();
            } catch (RuntimeException | Error e) {
                service.close();
                throw e;
            }
            return service;
        } catch (IOException e) {
            throw new UncheckedIOException("unable to start the " + name + " service", e);
        }
    }

    int port() {
        return port;
    }

    /** The response to {@code GET path}, head and body. */
    String get(String path) {
        return RawHttp.request(port, "GET", path);
    }

    /** The response to {@code POST path} with no body, head and body. */
    String post(String path) {
        return RawHttp.request(port, "POST", path);
    }

    /** The last lines the process wrote. */
    String logTail() {
        try {
            List<String> lines = Files.readAllLines(log);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - LOG_TAIL_LINES), lines.size()));
        } catch (IOException e) {
            return "(log unreadable: " + e + ")";
        }
    }

    /** Asks the process to end, as a termination signal does, and waits for the application to stop. */
    @Override
    public void close() {
        if (!process.isAlive()) {
            return;
        }
        process.destroy();
        try {
            if (!process.waitFor(STOP_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new AssertionError("the " + name + " service did not stop within " + STOP_TIMEOUT
                        + "; its log ends:\n" + logTail());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    private void awaitComposed() {
        long deadline = System.nanoTime() + BOOT_TIMEOUT.toNanos();
        String last = "no response yet";
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new AssertionError("the " + name + " service exited during boot with status "
                        + process.exitValue() + "; its log ends:\n" + logTail());
            }
            try {
                last = RawHttp.request(port, "GET", "/probe");
                if (last.startsWith("HTTP/1.1 200")) {
                    return;
                }
            } catch (UncheckedIOException notListeningYet) {
                last = notListeningYet.toString();
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for the " + name + " service", e);
            }
        }
        throw new AssertionError("the " + name + " service did not compose within " + BOOT_TIMEOUT
                + "; last probe: " + last + "; its log ends:\n" + logTail());
    }

    private static String classPath(List<Path> classDirectories) {
        String file = System.getProperty(CLASSPATH_FILE_PROPERTY);
        if (file == null) {
            throw new IllegalStateException("the system property " + CLASSPATH_FILE_PROPERTY
                    + " is not set; the surefire run of exeris-e2e-tests sets it");
        }
        List<String> entries = new ArrayList<>();
        classDirectories.forEach(directory -> entries.add(directory.toString()));
        entries.add(location(ServiceLauncher.class));
        try {
            entries.add(Files.readString(Path.of(file)).strip());
        } catch (IOException e) {
            throw new UncheckedIOException("unable to read " + file, e);
        }
        return String.join(java.io.File.pathSeparator, entries);
    }

    private static String location(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int reservePort() {
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(RawHttp.LOOPBACK, 0));
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException("unable to reserve a loopback port", e);
        }
    }
}
