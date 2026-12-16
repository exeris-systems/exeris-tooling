// ADR-115: the consumer lists one event of the producer, and the subscriber written from the producer's
// events.json compiles against the kernel with no producer class in the consumer.

def log = new File(basedir, 'build.log').text
assert !log.contains('EXT-PLUG-2006')
assert !log.contains('EXT-PLUG-2009')

def producerEvents = new File(basedir, 'producer/target/classes/META-INF/exeris/contract/events.json')
assert producerEvents.isFile()
assert producerEvents.text.contains('"ShipmentDispatchedEvent"')

def peers = new File(basedir, 'consumer/src/main/generated/java/eu/exeris/fixture/consumer/peers/shipping')
assert peers.list().sort() == ['Shipment.java', 'ShipmentClient.java', 'ShipmentEventSubscriber.java']

def subscriber = new File(peers, 'ShipmentEventSubscriber.java').text
assert subscriber.contains('new EventTypeSpec("ShipmentDispatchedEvent"')
assert subscriber.contains('"shipping.shipments.dispatched"')
assert subscriber.contains('protected void onShipmentDispatchedEvent(')
assert subscriber.contains('eventEngine.bus().subscribe(')
assert !subscriber.contains('eu.exeris.fixture.shipping')

def components = new File(basedir, 'consumer/src/main/generated/java/eu/exeris/fixture/consumer/RuntimeComponents.java').text
assert components.contains('shippingPeerShipmentEventSubscriber()')
assert components.contains('releasePeerSubscribers()')

def classes = new File(basedir, 'consumer/target/classes')
assert new File(classes, 'eu/exeris/fixture/consumer/peers/shipping/ShipmentEventSubscriber.class').isFile()
assert !new File(classes, 'eu/exeris/fixture/shipping').exists()
return true
