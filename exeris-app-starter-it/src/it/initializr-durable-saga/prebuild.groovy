// Runs the exeris-initializr jar this reactor built, as a separate process, twice: once with
// --durable-saga into generated/ and once without it into plain/, with the entity of the same name.
// The PostgreSQL driver is only declared at runtime scope, so the build resolves it and needs no
// database server. The plain project then gets the example's entity, so that the two builds generate
// from the same source and only the hand-written classes differ.
def jar = new File(initializrJar)
assert jar.isFile() : "no initializr jar at ${jar}"
def java = new File(System.getProperty('java.home'), 'bin/java').path

def run = { String label, List arguments ->
    def process = ([java, '-jar', jar.path] + arguments).execute(null, basedir)
    def out = new StringBuilder(), err = new StringBuilder()
    process.waitForProcessOutput(out, err)
    new File(basedir, "initializr-${label}.log").text = out.toString() + err.toString()
    assert process.exitValue() == 0 : "exeris-initializr (${label}) exited ${process.exitValue()}: ${err}"
}

[generated: ['--durable-saga'], plain: ['--entity=Order']].each { directory, option ->
    run(directory, ['--topology=backend-only', '--database=postgresql', '--integration-tests',
                    '--group-id=eu.exeris.fixture', '--artifact-id=initializr-durable-saga',
                    "--output-dir=${new File(basedir, directory).path}"] + option)
}

def entity = 'src/main/java/eu/exeris/fixture/initializr/durable/saga/domain/Order.java'
def example = new File(basedir, "generated/${entity}")
assert example.isFile() : "no entity at ${example}"
assert example.text.contains('@Saga(name = "OrderFulfilment"')
new File(basedir, "plain/${entity}").text = example.text
return true
