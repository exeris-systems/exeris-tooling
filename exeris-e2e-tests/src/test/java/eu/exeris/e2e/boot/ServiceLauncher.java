package eu.exeris.e2e.boot;

import java.lang.reflect.InvocationTargetException;
import java.time.Duration;

/**
 * The entry point of a service process: runs the emitted {@code Application} named by its argument,
 * and stops it when the process is asked to end.
 *
 * <p>{@code run()} does not return while the application serves. A termination signal interrupts the
 * thread that runs it, as {@link BootedApplication#close()} does in process, so the kernel shuts its
 * subsystems down and the event engine commits and closes before the JVM exits.
 */
public final class ServiceLauncher {

    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(75);

    private ServiceLauncher() {
    }

    /**
     * Runs the application until the process is asked to end.
     *
     * @param args the fully qualified name of the {@code Application} subclass
     * @throws Exception if the class cannot be loaded or constructed
     */
    public static void main(String[] args) throws Exception {
        Object application = Class.forName(args[0]).getDeclaredConstructor().newInstance();
        Thread runner = Thread.ofPlatform().name("emitted-application").unstarted(() -> {
            try {
                application.getClass().getMethod("run").invoke(application);
            } catch (InvocationTargetException e) {
                e.getCause().printStackTrace();
                System.exit(1);
            } catch (ReflectiveOperationException e) {
                e.printStackTrace();
                System.exit(1);
            }
        });
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            runner.interrupt();
            try {
                runner.join(STOP_TIMEOUT);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        runner.start();
        runner.join();
    }
}
