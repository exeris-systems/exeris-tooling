// A backend written with --durable-saga, and the same one written without it whose entity is the
// example's. A green build does not show that the hand-written classes reached the jar and its
// manifest, or that the build generated the same code for them as for the plain project.

def project = new File(basedir, 'generated')
def without = new File(basedir, 'plain')
def log = new File(basedir, 'build.log').text
def applicationClass = 'eu.exeris.fixture.initializr.durable.saga.InitializrDurableSagaApplication'
def sources = 'src/main/java/eu/exeris/fixture/initializr/durable/saga'

// The option wrote the example in place of the plain entity, the two classes and the script.
['domain/Order.java', 'OrderFulfilment.java', 'InitializrDurableSagaApplication.java'].each {
    assert new File(project, "${sources}/${it}").isFile() : "not written: ${it}"
}
assert !new File(project, "${sources}/domain/Item.java").exists()
def script = new File(project, 'durable-demo.sh')
assert script.isFile() && script.canExecute()
assert script.text.startsWith('#!/bin/sh\n')
assert !new File(without, 'durable-demo.sh').exists()
assert !new File(without, "${sources}/OrderFulfilment.java").exists()

// The manifest, the POM and the build agree on the class that starts the jar, and the build
// compiled the three classes.
def pom = new groovy.xml.XmlSlurper().parse(new File(project, 'pom.xml'))
assert pom.properties.'exeris.mainClass'.text() == applicationClass
assert pom.properties.'exeris.integrationTests'.text() == 'true'
def jar = new File(project, 'target/initializr-durable-saga.jar')
assert jar.isFile()
def attributes = new java.util.jar.JarFile(jar).withCloseable { it.manifest.mainAttributes }
assert attributes.getValue('Main-Class') == applicationClass
assert log.contains("Main class ${applicationClass} is in")
assert !log.contains('EXT-PLUG-2303')
def classes = new File(project, 'target/classes/eu/exeris/fixture/initializr/durable/saga')
['domain/Order.class', 'OrderFulfilment.class', 'InitializrDurableSagaApplication.class',
 'saga/OrderFulfilmentFlow.class'].each {
    assert new File(classes, it).isFile() : "not compiled: ${it}"
}
def plainPom = new groovy.xml.XmlSlurper().parse(new File(without, 'pom.xml'))
assert plainPom.properties.'exeris.mainClass'.text() == 'eu.exeris.fixture.initializr.durable.saga.Application'

// Every PostgreSQL project turns the kernel's saga persistence on, with or without the option.
[project, without].each { directory ->
    def compose = new File(directory, 'docker-compose.yml').text
    assert compose.contains('      EXERIS_PERSISTENCE_RUNMIGRATIONS: "true"\n      EXERIS_FLOW_PERSISTENCEENABLED: "true"\n')
    assert new File(directory, 'README.md').text.contains('-Dexeris.flow.persistenceEnabled=true')
}

// The option changes nothing the build generates: the generated main and test trees, and the
// metadata they were generated from, are the same byte for byte as for the plain project.
def tree = { File root ->
    def files = [:]
    root.eachFileRecurse(groovy.io.FileType.FILES) { files[root.toPath().relativize(it.toPath()).toString()] = it.bytes }
    files
}
['src/main/generated', 'src/test/generated', 'src/test/generated-it', 'target/classes/exeris-metadata'].each { path ->
    def left = tree(new File(project, path))
    def right = tree(new File(without, path))
    assert !left.isEmpty() : "${path} holds no file"
    assert left.keySet() == right.keySet() : "${path}: ${left.keySet() - right.keySet()} and ${right.keySet() - left.keySet()} differ"
    left.each { name, bytes ->
        assert Arrays.equals(bytes, right[name]) : "${path}/${name} differs with the option"
    }
}
assert new File(project, 'src/main/generated/java/eu/exeris/fixture/initializr/durable/saga/saga/OrderFulfilmentFlow.java').isFile()

// The generated tests ran and passed.
def reports = new File(project, 'target/surefire-reports')
def suites = reports.listFiles().findAll { it.name.startsWith('TEST-') && it.name.endsWith('.xml') }
assert suites.size() >= 3
def tests = suites.sum { new groovy.xml.XmlSlurper().parse(it).@tests.toInteger() }
def failed = suites.sum {
    def suite = new groovy.xml.XmlSlurper().parse(it)
    suite.@failures.toInteger() + suite.@errors.toInteger()
}
assert tests > 0 && failed == 0 : "${tests} generated test(s), ${failed} failed"
println "initializr-durable-saga: ${tests} generated test(s) passed"

// Pass 3 ran every generated integration test of the project under Failsafe, and none failed.
def itRoot = new File(project, 'src/test/generated-it/java')
def itClasses = []
itRoot.eachFileRecurse(groovy.io.FileType.FILES) {
    if (it.name.endsWith('IT.java')) {
        itClasses << itRoot.toPath().relativize(it.toPath()).toString().replace('.java', '').replace('/', '.')
    }
}
assert itClasses.size() >= 1 : "generated integration tests: ${itClasses}"
def failsafe = new File(project, 'target/failsafe-reports')
itClasses.each { name ->
    def report = new File(failsafe, "TEST-${name}.xml")
    assert report.isFile() : "no Failsafe report for ${name}"
    def suite = new groovy.xml.XmlSlurper().parse(report)
    assert suite.@tests.toInteger() > 0 : "${name} ran no test"
    assert suite.@failures.toInteger() + suite.@errors.toInteger() == 0 : "${name} failed"
}
def summary = new groovy.xml.XmlSlurper().parse(new File(failsafe, 'failsafe-summary.xml'))
assert summary.completed.text().toInteger() > 0
assert summary.failures.text().toInteger() + summary.errors.text().toInteger() == 0
println "initializr-durable-saga: ${itClasses.size()} integration test class(es) passed under Failsafe"

return true
