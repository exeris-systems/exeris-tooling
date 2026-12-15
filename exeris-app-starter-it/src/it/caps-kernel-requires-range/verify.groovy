// The range is refused by verify-capabilities, against the metadata of this build.

def log = new File(basedir, 'build.log').text
def refusals = log.readLines().findAll { it.contains('[Exeris] EXT-PLUG-2207: module ') }
assert !refusals.isEmpty() : 'expected EXT-PLUG-2207'
assert refusals[0].contains('eu.exeris.kernel.spi.persistence.TransactionalExecutor')
assert refusals[0].contains('[1.0,2.0)')
assert log.contains('[Exeris] EXT-PLUG-2201: ')

return true
