// What a green fixture build does not show by itself: that the tenant build's integration tests
// were generated, that Failsafe ran every one of them against PostgreSQL, and that none failed.

def log = new File(basedir, 'build.log').text

assert log.contains('exeris:generate skipped (exeris.codegen.skip=true)')
assert log.contains('Generating integration tests for the generated application')
assert !log.contains('EXT-GEN-3105')
assert !log.contains('EXT-PLUG-2004')

def it = new File(basedir, 'src/test/generated-it/java/eu/exeris/fixture/ledgers')
assert new File(it, 'testsupport/ApplicationUnderTest.java').isFile()
assert new File(it, 'testsupport/IntegrationTokens.java').isFile()
assert new File(it, 'handler/LedgerCrudIT.java').isFile()
assert new File(it, 'handler/LedgerTenantIsolationIT.java').isFile()
assert new File(it, 'RowLevelSecurityIT.java').isFile()
assert new File(it, 'GeneratedRoutePolicyIT.java').isFile()
assert new File(it, 'testsupport/ApplicationUnderTest.java').text.contains('PostgreSQLContainer')

// Failsafe ran them in pass 3 alone, and every generated *IT class has a report that passed.
def failsafeRuns = (log =~ /--- failsafe:[^:]+:integration-test \(exeris-integration-tests\)/).count
assert failsafeRuns == 1 : "Failsafe ran in ${failsafeRuns} passes, expected pass 3 alone"
def failsafe = new File(basedir, 'target/failsafe-reports')
def generated = []
new File(basedir, 'src/test/generated-it/java').eachFileRecurse { f ->
    if (f.name.endsWith('IT.java')) {
        generated << f.path.substring(new File(basedir, 'src/test/generated-it/java').path.length() + 1)
                .replace('.java', '').replace(File.separator, '.')
    }
}
assert generated.size() == 4 : "expected four generated *IT classes, found ${generated}"
generated.each { name ->
    def report = new File(failsafe, "TEST-${name}.xml")
    assert report.isFile() : "no Failsafe report for ${name}"
    def suite = new groovy.xml.XmlSlurper().parse(report)
    assert suite.@tests.text().toInteger() > 0 : "${name} ran no case"
    assert suite.@failures.text().toInteger() == 0 : "${name} has failures"
    assert suite.@errors.text().toInteger() == 0 : "${name} has errors"
}
def summary = new groovy.xml.XmlSlurper().parse(new File(failsafe, 'failsafe-summary.xml'))
assert summary.completed.text().toInteger() > 0
assert summary.failures.text().toInteger() == 0
assert summary.errors.text().toInteger() == 0

return true
