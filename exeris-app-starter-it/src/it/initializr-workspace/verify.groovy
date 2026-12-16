// A workspace of three services, the third consuming the first, built from the root in one
// reactor. A green two-pass build does not show by itself that the initializr wrote the workspace it
// documents, that the consumer generated its peer types from the producer's contract, or that each
// service's own tests ran.

def project = new File(basedir, 'generated')
def log = new File(basedir, 'build.log').text
def services = ['catalog', 'orders', 'storefront']

// The root is the parent of every service and aggregates them in the order they were added.
def root = new groovy.xml.XmlSlurper().parse(new File(project, 'pom.xml'))
assert root.parent.artifactId.text() == 'exeris-app-parent'
assert root.parent.version.text() == toolingVersion
assert root.packaging.text() == 'pom'
assert root.modules.module.collect { it.text() } == services
assert root.properties.'exeris.tests'.text() == 'true'
assert new File(project, 'exeris-workspace.json').isFile()

services.each { service ->
    def pom = new groovy.xml.XmlSlurper().parse(new File(project, "${service}/pom.xml"))
    assert pom.parent.artifactId.text() == 'initializr-workspace'
    assert pom.parent.version.text() == '0.1.0-SNAPSHOT'
    assert pom.properties.'exeris.mainClass'.text() == "eu.exeris.fixture.${service}.Application"
    assert pom.build.finalName.text() == service
    def versions = pom.dependencies.dependency.findAll { it.version.text() }
    assert versions.isEmpty() : "${service} declares a version the root manages: ${versions}"
}

// The reactor built a producer before its consumer.
assert log.indexOf('Reactor Build Order') >= 0
def order = log.substring(log.indexOf('Reactor Build Order'), log.indexOf('Reactor Summary') >= 0 ? log.indexOf('Reactor Summary') : log.length())
assert order.indexOf('catalog') < order.indexOf('storefront')

// Pass 1 skipped generation, pass 2 generated, verified and tested in every service.
assert log.contains('exeris:generate skipped (exeris.codegen.skip=true)')
assert log.count('Code generation complete') >= services.size()
assert !log.contains('EXT-PLUG-2004')
assert !log.contains('EXT-PLUG-2006')
assert !log.contains('EXT-PLUG-2008')

services.each { service ->
    def pkg = "eu/exeris/fixture/${service}"
    def generated = new File(project, "${service}/src/main/generated/java/${pkg}")
    ['Application.java', 'RuntimeComponents.java'].each {
        assert new File(generated, it).isFile() : "${service}: not generated: ${it}"
    }
    assert new File(project, "${service}/target/classes/db/migration").listFiles().any { it.name.endsWith('.sql') }
    assert log.contains("Main class eu.exeris.fixture.${service}.Application is in")
}

// The consumer's peer types and client come from the producer's contract; the producer's jar holds it.
def peers = new File(project, 'storefront/src/main/generated/java/eu/exeris/fixture/storefront/peers/catalog')
assert peers.isDirectory() : 'no peer package for catalog in storefront'
assert peers.list().contains("ItemClient.java") : "peer types: ${peers.list()}"
assert !new File(project, 'storefront/src/main/generated/java/eu/exeris/fixture/storefront/peers/orders').exists()
['catalog', 'orders', 'storefront'].each { service ->
    def jar = new File(project, "${service}/target/${service}.jar")
    assert jar.isFile() : "no jar for ${service}"
    new java.util.jar.JarFile(jar).withCloseable { jarFile ->
        def attributes = jarFile.manifest.mainAttributes
        assert attributes.getValue('Main-Class') == "eu.exeris.fixture.${service}.Application"
        assert jarFile.entries().toList().any { it.name.startsWith('META-INF/exeris/contract/') && !it.directory } :
                "${service}.jar holds no META-INF/exeris/contract/"
    }
}
// A directory a frontend would read a peer's contract from.
assert new File(project, 'catalog/target/classes/META-INF/exeris/contract').isDirectory()

// Each service's generated tests ran and passed.
def total = 0
services.each { service ->
    def reports = new File(project, "${service}/target/surefire-reports")
    def suites = reports.listFiles().findAll { it.name.startsWith('TEST-') && it.name.endsWith('.xml') }
    def tests = suites.sum { new groovy.xml.XmlSlurper().parse(it).@tests.toInteger() }
    def failed = suites.sum {
        def suite = new groovy.xml.XmlSlurper().parse(it)
        suite.@failures.toInteger() + suite.@errors.toInteger()
    }
    assert tests > 0 && failed == 0 : "${service}: ${tests} generated test(s), ${failed} failed"
    total += tests
}
println "initializr-workspace: ${total} generated test(s) passed in ${services.size()} services"

return true
