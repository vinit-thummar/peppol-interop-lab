package io.github.vinitthummar.peppollab.adapters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.vinitthummar.peppollab.api.AdapterContext;
import io.github.vinitthummar.peppollab.api.AdapterException;
import io.github.vinitthummar.peppollab.api.AdapterRequest;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.TargetConfig;
import io.github.vinitthummar.peppollab.core.DnsFixture;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DnsPublishTest {
  private static final String RECEIVER = "0088:0000000000024";
  private static final String OTHER = "0088:0000000000031";
  private final AdapterContext context = new AdapterContext(Path.of("reports"), false, Map.of());

  @Test
  void publishedParticipantRoutesToItsSmpUntilCleanup() throws Exception {
    try (DnsFixture fixture = DnsFixture.start(URI.create("http://127.0.0.1:1/embedded-smp"))) {
      DnsAdapter adapter = new DnsAdapter();
      TargetConfig target = new TargetConfig("dns", fixture.endpoint(), Map.of());

      AdapterResult published = adapter.execute(target, request(DnsAdapter.PUBLISH_ACTION,
          RECEIVER, Map.of("smpUrl", "http://phoss-smp:8080")), context);
      assertThat(published.outcome()).isEqualTo("SUCCESS");
      assertThat(published.evidence()).extracting(e -> e.type()).containsExactly("dns.publish");

      assertThat(lookup(adapter, target, RECEIVER)).isEqualTo("http://phoss-smp:8080");
      assertThat(lookup(adapter, target, OTHER)).isEqualTo("http://127.0.0.1:1/embedded-smp");

      adapter.cleanup(target, context);
      assertThat(lookup(adapter, target, RECEIVER)).isEqualTo("http://127.0.0.1:1/embedded-smp");
    }
  }

  @Test
  void publishingIsLimitedToLaboratoryServersAndZones() {
    DnsAdapter adapter = new DnsAdapter();
    TargetConfig remote = new TargetConfig("dns", URI.create("dns://192.0.2.10:53"), Map.of());
    TargetConfig local = new TargetConfig("dns", URI.create("dns://127.0.0.1:9"), Map.of());

    assertThat(assertThrows(AdapterException.class, () -> adapter.execute(remote,
        request(DnsAdapter.PUBLISH_ACTION, RECEIVER, Map.of("smpUrl", "http://smp.test")), context))
        .getMessage()).contains("only updates loopback laboratory DNS servers");
    for (String zone : new String[] {"acc.edelivery.tech.ec.europa.eu", "edelivery.tech.ec.europa.eu"}) {
      Map<String, Object> parameters = new HashMap<>(Map.of(
          "participantValue", RECEIVER, "smlZone", zone, "smpUrl", "http://smp.test"));
      assertThat(assertThrows(AdapterException.class, () -> adapter.execute(local,
          new AdapterRequest(DnsAdapter.PUBLISH_ACTION, parameters, Duration.ofSeconds(1)), context))
          .getMessage()).contains("is never allowed");
    }
    assertThat(assertThrows(AdapterException.class, () -> adapter.execute(local,
        request(DnsAdapter.PUBLISH_ACTION, RECEIVER, Map.of("smpUrl", "ftp://smp.test")), context))
        .getMessage()).contains("absolute http(s) 'smpUrl'");
  }

  @Test
  void mirrorsThePeppolTestZoneOnlyForPublishedNamesAndOnlyWhenTheTargetOptsIn() throws Exception {
    String testZone = DnsFixture.PEPPOL_TEST_ZONE_NAME;
    try (DnsFixture fixture = DnsFixture.start(URI.create("http://127.0.0.1:1/embedded-smp"))) {
      DnsAdapter adapter = new DnsAdapter();
      TargetConfig plain = new TargetConfig("dns", fixture.endpoint(), Map.of());
      TargetConfig mirror = new TargetConfig("dns", fixture.endpoint(),
          Map.of("mirrorPeppolTestZone", "true"));

      assertThat(assertThrows(AdapterException.class, () -> adapter.execute(plain,
          zoneRequest(RECEIVER, testZone), context)).getMessage()).contains("is never allowed");
      assertThat(assertThrows(AdapterException.class, () -> adapter.execute(mirror,
          zoneRequest(RECEIVER, "participant.sml.prod.tech.peppol.org"), context)).getMessage())
          .contains("is never allowed");

      assertThat(adapter.execute(mirror, zoneRequest(RECEIVER, testZone), context).outcome())
          .isEqualTo("SUCCESS");
      assertThat(zoneLookup(adapter, mirror, RECEIVER, testZone).outputs())
          .containsEntry("smpBaseUrl", "http://phoss-smp:8080");
      // Nothing else in the mirrored zone resolves: it never stands in for a real registration.
      assertThat(zoneLookup(adapter, mirror, OTHER, testZone).outcome()).isEqualTo("NXDOMAIN");

      adapter.cleanup(mirror, context);
      assertThat(zoneLookup(adapter, mirror, RECEIVER, testZone).outcome()).isEqualTo("NXDOMAIN");
    }
  }

  @Test
  void theNetworkListenerAnswersButRefusesUpdates() throws Exception {
    int port;
    try (java.net.ServerSocket probe = new java.net.ServerSocket(0, 1,
        java.net.InetAddress.getLoopbackAddress())) {
      port = probe.getLocalPort();
    }
    try (DnsFixture fixture = DnsFixture.start(URI.create("http://127.0.0.1:1/embedded-smp"))) {
      fixture.listen(new java.net.InetSocketAddress("127.0.0.1", port));
      DnsAdapter adapter = new DnsAdapter();
      TargetConfig loopback = new TargetConfig("dns", fixture.endpoint(),
          Map.of("mirrorPeppolTestZone", "true"));
      TargetConfig network = new TargetConfig("dns", URI.create("dns://127.0.0.1:" + port),
          Map.of("mirrorPeppolTestZone", "true"));
      String testZone = DnsFixture.PEPPOL_TEST_ZONE_NAME;

      adapter.execute(loopback, zoneRequest(RECEIVER, testZone), context);
      assertThat(zoneLookup(adapter, network, RECEIVER, testZone).outputs())
          .containsEntry("smpBaseUrl", "http://phoss-smp:8080");

      org.xbill.DNS.Update update = new org.xbill.DNS.Update(
          org.xbill.DNS.Name.fromString(testZone + "."));
      update.delete(org.xbill.DNS.Name.fromString("x." + testZone + "."));
      org.xbill.DNS.SimpleResolver resolver = new org.xbill.DNS.SimpleResolver("127.0.0.1");
      resolver.setPort(port);
      assertThat(resolver.send(update).getRcode()).isEqualTo(org.xbill.DNS.Rcode.REFUSED);
      adapter.cleanup(loopback, context);
    }
  }

  private AdapterResult zoneLookup(DnsAdapter adapter, TargetConfig target, String participant,
      String zone) throws AdapterException {
    Map<String, Object> parameters = new HashMap<>(Map.of(
        "participantScheme", "iso6523-actorid-upis", "participantValue", participant,
        "smlZone", zone, "type", "NAPTR"));
    return adapter.execute(target, new AdapterRequest("dns.lookup", parameters, Duration.ofSeconds(3)),
        context);
  }

  private static AdapterRequest zoneRequest(String participant, String zone) {
    Map<String, Object> parameters = new HashMap<>(Map.of(
        "participantScheme", "iso6523-actorid-upis", "participantValue", participant,
        "smlZone", zone, "smpUrl", "http://phoss-smp:8080"));
    return new AdapterRequest(DnsAdapter.PUBLISH_ACTION, parameters, Duration.ofSeconds(3));
  }

  private static String lookup(DnsAdapter adapter, TargetConfig target, String participant)
      throws AdapterException {
    AdapterResult result = adapter.execute(target,
        request("dns.lookup", participant, Map.of("type", "NAPTR", "tcp", "true")),
        new AdapterContext(Path.of("reports"), false, Map.of()));
    assertThat(result.outcome()).isEqualTo("SUCCESS");
    return result.outputs().get("smpBaseUrl");
  }

  private static AdapterRequest request(String action, String participant, Map<String, Object> extra) {
    Map<String, Object> parameters = new HashMap<>(extra);
    parameters.put("participantScheme", "iso6523-actorid-upis");
    parameters.put("participantValue", participant);
    parameters.put("smlZone", "sml.test");
    return new AdapterRequest(action, parameters, Duration.ofSeconds(3));
  }
}
