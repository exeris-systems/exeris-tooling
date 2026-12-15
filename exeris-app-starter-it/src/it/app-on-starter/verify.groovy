// What a green fixture build does not show by itself: that each step ran, and that the fixture
// still reaches the imports exeris-app-starter exists to carry. Without the import checks, an
// edit to the fixture could stop exercising Jackson 3 or the composition runtime and the build
// would stay green while checking less.

def log = new File(basedir, 'build.log').text

// D2: the first pass seeds the metadata with generation skipped.
assert log.contains('exeris:generate skipped (exeris.codegen.skip=true)')

// The second pass ran the three bound goals against fresh metadata.
assert log.contains('Code generation complete')
assert log.contains('Capability graph valid (1 module(s), fresh metadata)')
assert log.contains('Cap-tier Wall clean (1 module(s)')
assert log.contains('Runtime drivers present for all')

// exeris:generate found every artefact the generated code imports, main and tests, on the
// classpaths the starter and the fixture's test scope build.
assert log.contains('Classpath carries all 6 artefact(s) the generated code imports')
assert !log.contains('EXT-PLUG-2004')

def generated = new File(basedir, 'src/main/generated/java/eu/exeris/fixture/notes')
def application = new File(generated, 'Application.java').text
assert application.contains('import eu.exeris.sdk.composition.runtime.CompositionConductor;')
// Note declares no graph node, saga or domain event, so the app boots none of their subsystems.
assert application.contains('return "http,persistence,crypto";')
assert new File(generated, 'repository/NoteRepository.java').text
        .contains('import tools.jackson.databind.ObjectMapper;')

// exeris-app-parent's <resource> entry: the generated migrations and OpenAPI reach the classpath.
def classes = new File(basedir, 'target/classes')
def migrations = new File(classes, 'db/migration').listFiles()
assert migrations != null && migrations.any { it.name.endsWith('.sql') }
assert new File(classes, 'openapi/note-api.yaml').isFile()

// The generated tests ran (ADR-058), on the surefire exeris-app-parent configures.
def reports = new File(basedir, 'target/surefire-reports')
['repository.NoteRepositoryTest', 'handler.NoteHandlerTest', 'service.NoteServiceTest'].each {
    assert new File(reports, "TEST-eu.exeris.fixture.notes.${it}.xml").isFile()
}

// The application leaves exeris.integrationTests off, so exeris-app-parent's integration-test
// profile is inactive: no Failsafe ran NoteArchiveIT, the *IT class of its own.
assert !new File(basedir, 'target/failsafe-reports').exists()
assert !log.contains('--- failsafe:')

// Effective POM (pass 3, under -P release): the application's own blanks, none of Exeris's
// publication metadata, and no publishing inherited from exeris-app-bom's profile.
def pom = new groovy.xml.XmlSlurper().parse(new File(basedir, 'target/effective-pom.xml'))
assert pom.url.text() == ''
assert pom.licenses.license.name.text() == ''
assert pom.developers.developer.name.text() == ''
assert pom.scm.url.text() == '' && pom.scm.connection.text() == '' && pom.scm.developerConnection.text() == ''
assert pom.description.text() == 'An application built on exeris-app-parent and exeris-app-starter.'
assert pom.distributionManagement.size() == 0
def effective = new File(basedir, 'target/effective-pom.xml').text
['github.com/exeris-systems', 'exeris.eu', 'Apache License'].each { assert !effective.contains(it) }
def plugins = pom.build.plugins.plugin.artifactId*.text()
['maven-gpg-plugin', 'central-publishing-maven-plugin', 'maven-source-plugin', 'maven-javadoc-plugin',
 'maven-failsafe-plugin'].each {
    assert !plugins.contains(it)
}

// The literal versions exeris-app-bom passes on are the ones this reactor built (ADR-091
// obligation 1): the property, the plugin the parent binds, and the processor on the compiler's
// annotationProcessorPaths.
assert pom.properties.'exeris.tooling.version'.text() == toolingVersion :
        "exeris.tooling.version is ${pom.properties.'exeris.tooling.version'.text()}, the reactor built ${toolingVersion}"
def codegen = pom.build.plugins.plugin.find { it.artifactId.text() == 'exeris-codegen-maven-plugin' }
assert codegen.version.text() == toolingVersion :
        "exeris-codegen-maven-plugin is ${codegen.version.text()}, the reactor built ${toolingVersion}"
def compiler = pom.build.plugins.plugin.find { it.artifactId.text() == 'maven-compiler-plugin' }
def processor = compiler.configuration.annotationProcessorPaths.path.find { it.artifactId.text() == 'exeris-processor' }
assert processor.version.text() == toolingVersion :
        "exeris-processor on annotationProcessorPaths is ${processor.version.text()}, the reactor built ${toolingVersion}"

// The launchable layout exeris-app-parent writes at package (ADR-091 Amendment 8). The application
// sets no exeris.mainClass, so the manifest names no Main-Class; it lists every jar of target/lib
// and nothing else, and carries the native-access grant.
def jar = new File(basedir, 'target/app-on-starter-1.0.0.jar')
assert jar.isFile()
def attributes = new java.util.jar.JarFile(jar).withCloseable { it.manifest.mainAttributes }
assert attributes.getValue('Main-Class') == null
assert attributes.getValue('Enable-Native-Access') == 'ALL-UNNAMED'
def classPath = attributes.getValue('Class-Path').split(' ') as List
assert classPath.every { it.startsWith('lib/') }
def listed = classPath.collect { it.substring('lib/'.length()) } as Set
def copied = new File(basedir, 'target/lib').list() as Set
assert listed == copied : "Class-Path names ${listed - copied}, lib/ holds ${copied - listed} unnamed"
assert listed.any { it.startsWith('exeris-kernel-community-') && it.endsWith('.jar') }
assert !copied.any { it.endsWith('.pom') }

// The versions of the two plugins come from one place: the entry the build uses and the parent's
// pluginManagement entry name the same one.
['maven-jar-plugin', 'maven-dependency-plugin'].each { artifactId ->
    def used = pom.build.plugins.plugin.find { it.artifactId.text() == artifactId }.version.text()
    def managed = pom.build.pluginManagement.plugins.plugin.find { it.artifactId.text() == artifactId }.version.text()
    assert used ==~ /\d+\.\d+\.\d+/ : "${artifactId} is ${used}"
    assert used == managed : "${artifactId}: the build uses ${used}, the parent's pluginManagement names ${managed}"
}

return true
