// exeris:generate and exeris:verify-capabilities each resolve the graph; both must find the kernel
// SPI type on the compile classpath and say that the kernel provides it.

def log = new File(basedir, 'build.log').text
def kernelLine = 'module eu.exeris.fixture.kernelreq.LedgerModule @Requires eu.exeris.kernel.spi.persistence.TransactionalExecutor'
def provided = log.readLines().findAll { it.contains(kernelLine) && it.contains('provided by the kernel') }
// Exactly two lines: exeris:generate and exeris:verify-capabilities print one each; exeris:contract
// writes the manifest and prints none.
assert provided.size() == 2 : "expected generate and verify-capabilities to report the kernel requirement once each, found ${provided.size()}"
assert log.contains('Capability graph valid (1 module(s), fresh metadata)')
assert !log.contains('EXT-PLUG-2207')
assert !log.contains('EXT-PLUG-2208')

def manifest = new File(basedir, 'src/main/generated/java/cap-manifest.json').text
assert manifest.contains('"service" : "eu.exeris.kernel.spi.persistence.TransactionalExecutor"')
assert manifest.contains('"providedByKernel" : true')
assert manifest.contains('"schemaVersion" : 2')

return true
