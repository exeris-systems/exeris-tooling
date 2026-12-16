// The build must fail because the integration tests found no PostgreSQL, and say so: the report
// carries the message that names the three ways out, so a reader of it needs nothing else.

def log = new File(basedir, 'build.log').text

assert log.contains('Generating integration tests for the generated application')
assert !log.contains('EXT-GEN-3105')
assert !log.contains('EXT-PLUG-2004')

def failsafe = new File(basedir, 'target/failsafe-reports')
def reports = failsafe.listFiles().findAll { it.name.startsWith('TEST-') && it.name.endsWith('IT.xml') }
assert !reports.isEmpty() : 'Failsafe wrote no report'
def text = reports.collect { it.text }.join('\n')
assert text.contains('no PostgreSQL server for the integration tests') : 'the failure does not say why'
assert text.contains('Docker is not available')
assert text.contains('-Dexeris.it.postgres.url')
assert text.contains('-DskipITs')
def summary = new groovy.xml.XmlSlurper().parse(new File(failsafe, 'failsafe-summary.xml'))
assert summary.completed.text().toInteger() > 0
assert summary.errors.text().toInteger() + summary.failures.text().toInteger() == summary.completed.text().toInteger() :
        'a case passed without a PostgreSQL server'

return true
