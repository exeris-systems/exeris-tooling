// The build log of the whole fixture holds all six passes; each assertion is about the pass that
// owns the line, found by its goal line.

def log = new File(basedir, 'build.log').text

// Pass 4 named the cause and the two passes, once.
def refusals = log.readLines().findAll { it.contains('[Exeris] EXT-PLUG-2008: ') }
assert refusals.size() == 1 : "expected one EXT-PLUG-2008, found ${refusals.size()}"
def refusal = log.substring(log.indexOf('[Exeris] EXT-PLUG-2008: '))
assert refusal.contains('eu.exeris.fixture.stale.domain.Note')
assert refusal.contains('mvn compile -Dexeris.codegen.skip=true')

// Refused before any file was written, so javac never compiled the old shape against the new
// source: the only compilation failure in the log is not in pass 4.
def beforeRefusal = log.substring(0, log.indexOf('[Exeris] EXT-PLUG-2008: '))
assert !beforeRefusal.contains('COMPILATION ERROR')

// Pass 6 generated from the refreshed metadata, and the generated tree carries the new type.
def repository = new File(basedir, 'src/main/generated/java/eu/exeris/fixture/stale/repository/NoteRepository.java').text
assert repository.contains('Integer')
assert log.contains('BUILD SUCCESS')

return true
