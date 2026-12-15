// Starts the jar the build wrote with java -jar, from another directory, and checks that the
// application composes: the manifest names the main class, the class path is target/lib, and no
// JVM flag is passed.

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.jar.JarFile

def jarFile = new File(basedir, 'target/app-launch.jar')
assert jarFile.isFile() : "no ${jarFile}"

// The manifest the parent configures: the entry point, the class path and the native-access grant.
def attributes = new JarFile(jarFile).withCloseable { it.manifest.mainAttributes }
assert attributes.getValue('Main-Class') == 'eu.exeris.fixture.launch.Application'
assert attributes.getValue('Enable-Native-Access') == 'ALL-UNNAMED'
def classPath = attributes.getValue('Class-Path').split(' ') as List
assert classPath.every { it.startsWith('lib/') && new File(basedir, "target/${it}").isFile() }
assert classPath.any { it.startsWith('lib/exeris-kernel-community-') }

// The one run of the generated application, on H2, with the keys a deployment sets. The URL is the
// form DatabaseType and the generated integration-test support use.
def java = new File(System.getProperty('java.home'), 'bin/java').path
def port = new ServerSocket(0).withCloseable { it.localPort }
def log = new File(basedir, 'target/launch.log')
def command = [java,
               "-Dexeris.http.port=${port}",
               '-Dexeris.http.bindHost=127.0.0.1',
               '-Dexeris.persistence.jdbcUrl=jdbc:h2:mem:app_launch;MODE=PostgreSQL;DB_CLOSE_DELAY=-1',
               '-Dexeris.persistence.username=app_launch', '-Dexeris.persistence.password=app_launch',
               '-Dexeris.persistence.rlsEnabled=false',
               '-Dexeris.persistence.runMigrations=true',
               '-jar', jarFile.path]
def process = new ProcessBuilder(command.collect { it.toString() })
        .directory(new File(System.getProperty('java.io.tmpdir')))
        .redirectErrorStream(true)
        .redirectOutput(log)
        .start()
try {
    // Ready is an answer other than 503 from a path no route serves, as in the generated
    // integration-test support: 503 is the kernel before its subsystems are composed.
    def client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
    def request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:${port}/exeris-launch-readiness"))
            .timeout(Duration.ofSeconds(5)).GET().build()
    def deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos()
    def status = -1
    def last = 'no response yet'
    while (System.nanoTime() < deadline && status < 0) {
        assert process.isAlive() : "the application exited with ${process.exitValue()} during boot:\n${log.text}"
        try {
            def answered = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
            if (answered != 503) {
                status = answered
            } else {
                last = 'status 503'
            }
        } catch (IOException e) {
            last = e.toString()
        }
        if (status < 0) {
            Thread.sleep(100)
        }
    }
    assert status > 0 : "the application did not compose; last probe: ${last}\n${log.text}"
    println "app-launch: java -jar answered ${status} on port ${port}"
} finally {
    process.destroy()
    if (!process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) {
        process.destroyForcibly().waitFor()
    }
}

// The manifest's grant reaches code on the class path: the JDK prints no restricted-method warning.
assert !log.text.contains('restricted method') : log.text

return true
