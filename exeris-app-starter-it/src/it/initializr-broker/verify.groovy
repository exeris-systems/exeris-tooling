// A workspace written with --broker=kafka, and the same one written without it. A green build does
// not show that the option left the generated code alone, that the broker's binding reached the
// jars, or that a service added later kept the workspace's choice.

def with = new File(basedir, 'generated')
def without = new File(basedir, 'plain')
def services = ['catalog', 'orders']

// What the option writes.
services.each { service ->
    def pom = new groovy.xml.XmlSlurper().parse(new File(with, "${service}/pom.xml"))
    def kafka = pom.dependencies.dependency.findAll { it.artifactId.text() == 'exeris-kernel-community-kafka' }
    assert kafka.size() == 1 : "${service}: the Kafka binding is declared ${kafka.size()} times"
    assert kafka[0].groupId.text() == 'eu.exeris'
    assert kafka[0].version.text() == '${exeris.kernel.version}'
    assert kafka[0].scope.text() == 'runtime'

    def properties = new File(with, "${service}/kafka-consumer.properties")
    assert properties.isFile() : "${service}: no kafka-consumer.properties"
    assert properties.readLines().contains('enable.auto.commit=false')
    assert !new File(without, "${service}/kafka-consumer.properties").exists()
    def plainPom = new groovy.xml.XmlSlurper().parse(new File(without, "${service}/pom.xml"))
    assert plainPom.dependencies.dependency.findAll { it.artifactId.text() == 'exeris-kernel-community-kafka' }.isEmpty()

    // The binding is in the jar's class path, so java -jar and the Dockerfile start it.
    def libs = new File(with, "${service}/target/lib").list().toList()
    assert libs.any { it.startsWith('exeris-kernel-community-kafka-') && it.endsWith('.jar') } : "${service}: ${libs}"
    assert libs.any { it.startsWith('kafka-clients-') } : "${service}: no kafka-clients in ${libs}"
    new java.util.jar.JarFile(new File(with, "${service}/target/${service}.jar")).withCloseable { jarFile ->
        assert jarFile.manifest.mainAttributes.getValue('Class-Path').contains('lib/exeris-kernel-community-kafka-')
    }
    def plainLibs = new File(without, "${service}/target/lib").list().toList()
    assert plainLibs.every { !it.startsWith('exeris-kernel-community-kafka-') && !it.startsWith('kafka-clients-') }
}

// The broker, and each service's consumer settings, are in the compose file; the descriptor kept the
// choice across the added service.
def compose = new File(with, 'docker-compose.yml').text
assert compose.contains('\n  kafka:\n    image: apache/kafka:')
assert compose.contains('EXERIS_EVENTS_KAFKA_TOPIC_PREFIX: "initializr-broker."')
services.each { service ->
    assert compose.contains("EXERIS_EVENTS_KAFKA_GROUP_ID: \"${service}\"") : "no consumer group of ${service}"
    assert compose.contains("./${service}/kafka-consumer.properties:/etc/exeris/kafka-consumer.properties:ro")
}
assert compose.count('EXERIS_EVENTS_KAFKA_TOPIC_PREFIX') == services.size()
assert !new File(without, 'docker-compose.yml').text.toLowerCase().contains('kafka')
assert new File(with, 'exeris-workspace.json').text.contains('"broker": "kafka"')
assert !new File(without, 'exeris-workspace.json').text.contains('"broker":')

// docker compose config parses and validates both files, and starts nothing.
def dockerCompose = { File directory, List<String> arguments ->
    def process = (['docker', 'compose'] + arguments).execute(null, directory)
    def out = new StringBuilder(), err = new StringBuilder()
    process.waitForProcessOutput(out, err)
    [process.exitValue(), out.toString() + err.toString()]
}
def available = false
try {
    available = dockerCompose(with, ['version'])[0] == 0
} catch (IOException ignored) {
    available = false
}
if (available) {
    [with, without].each { directory ->
        def (status, output) = dockerCompose(directory, ['config', '--quiet'])
        assert status == 0 : "docker compose config rejected ${directory.name}/docker-compose.yml: ${output}"
    }
    def (status, listed) = dockerCompose(with, ['config', '--services'])
    assert status == 0 && listed.readLines().contains('kafka')
} else {
    println 'initializr-broker: the Docker CLI with the compose plugin is not installed, so docker compose config did not run'
}

// The option changes nothing the build generates: the generated main and test trees, and the
// metadata they were generated from, are the same byte for byte.
def tree = { File root ->
    def files = [:]
    root.eachFileRecurse(groovy.io.FileType.FILES) { files[root.toPath().relativize(it.toPath()).toString()] = it.bytes }
    files
}
services.each { service ->
    ['src/main/generated', 'src/test/generated', 'target/classes/exeris-metadata'].each { path ->
        def left = tree(new File(with, "${service}/${path}"))
        def right = tree(new File(without, "${service}/${path}"))
        assert !left.isEmpty() : "${service}/${path} holds no file"
        assert left.keySet() == right.keySet() : "${service}/${path}: ${left.keySet() - right.keySet()} and ${right.keySet() - left.keySet()} differ"
        left.each { name, bytes ->
            assert Arrays.equals(bytes, right[name]) : "${service}/${path}/${name} differs with the broker"
        }
    }
    // The hand-written source is the same too.
    def source = tree(new File(with, "${service}/src/main/java"))
    assert source.keySet() == tree(new File(without, "${service}/src/main/java")).keySet()
}

// The events path was generated: the event the fixture declares has a publisher.
assert tree(new File(with, 'catalog/src/main/generated')).keySet().any { it.endsWith('ItemEventPublisher.java') }

// Each service's generated tests ran.
services.each { service ->
    def reports = new File(with, "${service}/target/surefire-reports")
    def suites = reports.listFiles().findAll { it.name.startsWith('TEST-') && it.name.endsWith('.xml') }
    def tests = suites.sum { new groovy.xml.XmlSlurper().parse(it).@tests.toInteger() }
    def failed = suites.sum {
        def suite = new groovy.xml.XmlSlurper().parse(it)
        suite.@failures.toInteger() + suite.@errors.toInteger()
    }
    assert tests > 0 && failed == 0 : "${service}: ${tests} generated test(s), ${failed} failed"
}
println "initializr-broker: the generated trees of ${services.size()} services are the same with and without the broker"
return true
