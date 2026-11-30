// ADR-048 Amendment 3, section 14: the consumer's generated peer types and client compile against
// the kernel, and the producer's classes are nowhere in the consumer.

def log = new File(basedir, 'build.log').text
assert log.contains("Peer 'shipping': contract read (1 entity file(s), 0 enum file(s))")
assert !log.contains('EXT-PLUG-2006')

def peers = new File(basedir, 'consumer/src/main/generated/java/eu/exeris/fixture/consumer/peers/shipping')
assert peers.list().sort() == ['Shipment.java', 'ShipmentClient.java']

def client = new File(peers, 'ShipmentClient.java').text
assert client.contains('public ShipmentClient(KernelWebClient webClient, String authority)')
assert client.contains('webClient.withAuthority(authority)')
assert client.contains('BASE_PATH = "/shipments"')
assert !client.contains('Resolver')

// The producer's package appears in no peer file, and none of its classes is in the consumer's output.
peers.listFiles().each { f -> assert !f.text.contains('eu.exeris.fixture.shipping') : f.name }
def classes = new File(basedir, 'consumer/target/classes')
assert new File(classes, 'eu/exeris/fixture/consumer/peers/shipping/ShipmentClient.class').isFile()
assert new File(classes, 'eu/exeris/fixture/consumer/peers/shipping/Shipment.class').isFile()
assert !new File(classes, 'eu/exeris/fixture/shipping').exists()
return true
