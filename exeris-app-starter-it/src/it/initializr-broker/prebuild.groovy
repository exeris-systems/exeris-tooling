// Runs the exeris-initializr jar this reactor built, as a separate process, twice: once with
// --broker=kafka into generated/ and once without it into plain/. Each run writes a PostgreSQL
// workspace of one service and adds a second that consumes the first. The PostgreSQL driver is only
// declared at runtime scope, so the build resolves it and needs no database server. The first
// service's entity declares a @DomainEvent, so the events path is generated and compared.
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

[generated: ['--broker=kafka'], plain: []].each { directory, broker ->
    def workspace = new File(basedir, directory).path
    run("${directory}-write", ['--topology=workspace', '--database=postgresql',
                               '--group-id=eu.exeris.fixture', '--artifact-id=initializr-broker',
                               '--services=catalog', "--output-dir=${workspace}"] + broker)
    def entity = new File(workspace, 'catalog/src/main/java/eu/exeris/fixture/catalog/domain/Item.java')
    assert entity.isFile() : "no entity at ${entity}"
    def source = entity.text
    def marker = '@ExerisDomain(module = "items", path = "/items")'
    assert source.contains(marker)
    entity.text = source.replace('import eu.exeris.sdk.annotation.ExerisDomain;',
            'import eu.exeris.sdk.annotation.DomainEvent;\nimport eu.exeris.sdk.annotation.ExerisDomain;')
            .replace(marker, '@DomainEvent(name = "ItemCreated", topic = "items.created", trigger = DomainEvent.Trigger.CREATE)\n' + marker)
    // The workspace's broker is not repeated: a service added to it keeps it.
    run("${directory}-add", ["--add-to=${workspace}", '--artifact-id=orders', '--consumes=catalog',
                             '--entity=Basket'])
}
return true
