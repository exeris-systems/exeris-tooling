// Runs the exeris-initializr jar this reactor built, as a separate process: once to write a
// workspace of two services, once to add a third that consumes the first. H2, not the PostgreSQL
// default: the offline reactor build resolves the H2 driver from its own repository, and building
// and testing the workspace need no database server.
def jar = new File(initializrJar)
assert jar.isFile() : "no initializr jar at ${jar}"
def java = new File(System.getProperty('java.home'), 'bin/java').path
def workspace = new File(basedir, 'generated').path

def run = { String label, List arguments ->
    def process = ([java, '-jar', jar.path] + arguments).execute(null, basedir)
    def out = new StringBuilder(), err = new StringBuilder()
    process.waitForProcessOutput(out, err)
    new File(basedir, "initializr-${label}.log").text = out.toString() + err.toString()
    assert process.exitValue() == 0 : "exeris-initializr (${label}) exited ${process.exitValue()}: ${err}"
}

run('write', ['--topology=workspace', '--database=h2',
              '--group-id=eu.exeris.fixture', '--artifact-id=initializr-workspace',
              '--services=catalog,orders', "--output-dir=${workspace}"])
run('add', ["--add-to=${workspace}", '--artifact-id=storefront', '--consumes=catalog',
            '--entity=Basket'])
return true
