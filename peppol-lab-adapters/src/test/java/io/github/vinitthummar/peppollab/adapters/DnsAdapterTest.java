package io.github.vinitthummar.peppollab.adapters;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.vinitthummar.peppollab.api.AdapterContext;
import io.github.vinitthummar.peppollab.api.AdapterException;
import io.github.vinitthummar.peppollab.api.AdapterRequest;
import io.github.vinitthummar.peppollab.api.TargetConfig;
import io.github.vinitthummar.peppollab.core.DnsFixture;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DnsAdapterTest {
  @Test
  void doctorPerformsAReadOnlyResolverProbe() throws Exception {
    try (DnsFixture fixture = DnsFixture.start(URI.create("http://127.0.0.1:8080"))) {
      var checks = new DnsAdapter().doctor(
          new TargetConfig("dns", fixture.endpoint(), Map.of()),
          new AdapterContext(Path.of("reports"), false, Map.of()));

      assertTrue(checks.stream().allMatch(check -> check.successful()));
      assertTrue(checks.stream().anyMatch(check -> check.name().equals("DNS connectivity")));
    }
  }

  @Test
  void blocksProductionDiscoveryNamesUntilExplicitlyAllowed() {
    DnsAdapter adapter = new DnsAdapter();
    TargetConfig target = new TargetConfig("dns", URI.create("dns://127.0.0.1:9"), Map.of());
    AdapterRequest request = new AdapterRequest(
        "dns.lookup",
        Map.of("name", "B-hash.iso6523-actorid-upis.edelivery.tech.ec.europa.eu", "type", "NAPTR"),
        Duration.ofMillis(10));

    AdapterException blocked = assertThrows(
        AdapterException.class,
        () -> adapter.execute(target, request, new AdapterContext(Path.of("reports"), false, Map.of())));
    assertFalse(blocked.isInfrastructureFailure());
    assertTrue(blocked.getMessage().contains("--allow-production"));
  }

  @Test
  void exposesTheSmpUrlAsAStructuredOutput() throws Exception {
    URI smp = URI.create("http://127.0.0.1:8181");
    try (DnsFixture fixture = DnsFixture.start(smp)) {
      var result = new DnsAdapter().execute(
          new TargetConfig("dns", fixture.endpoint(), Map.of()),
          new AdapterRequest(
              "dns.lookup", Map.of("name", "ok.sml.test", "type", "NAPTR"),
              Duration.ofSeconds(1)),
          new AdapterContext(Path.of("reports"), false, Map.of()));

      assertThat(result.outputs())
          .containsEntry("smpBaseUrl", smp.toString())
          .containsEntry("rcode", "NOERROR");
    }
  }

  @Test
  void derivesTheSmlNaptrNameFromTheParticipantWithTheReferenceHashing() throws Exception {
    String derived = DnsAdapter.queryName(Map.of(
        "participantScheme", "iso6523-actorid-upis",
        "participantValue", "0088:0000000000024",
        "smlZone", "sml.test"));

    byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
        .digest("0088:0000000000024".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    String base32 = new org.apache.commons.codec.binary.Base32().encodeToString(hash)
        .replace("=", "");
    assertThat(derived.toLowerCase(java.util.Locale.ROOT).replaceAll("\\.$", ""))
        .isEqualTo(base32.toLowerCase(java.util.Locale.ROOT) + ".iso6523-actorid-upis.sml.test");
    assertThat(DnsAdapter.queryName(Map.of(
            "participantValue", "0088:0000000000024", "smlZone", "sml.test")))
        .isEqualTo(derived);
  }

  @Test
  void participantLookupNeedsAZoneAndCannotAlsoNameTheRecord() {
    assertThat(assertThrows(AdapterException.class, () -> DnsAdapter.queryName(Map.of(
        "participantValue", "0088:0000000000024"))).getMessage()).contains("smlZone");
    assertThat(assertThrows(AdapterException.class, () -> DnsAdapter.queryName(Map.of(
        "participantValue", "0088:0000000000024", "smlZone", "sml.test", "name", "x.sml.test")))
        .getMessage()).contains("either 'name' or 'participantValue'");
  }

  @Test
  void participantDerivedNamesInProductionZonesAreBlocked() {
    AdapterException blocked = assertThrows(AdapterException.class, () -> new DnsAdapter().execute(
        new TargetConfig("dns", URI.create("dns://127.0.0.1:9"), Map.of()),
        new AdapterRequest("dns.lookup", Map.of(
            "participantValue", "0088:0000000000024",
            "smlZone", "edelivery.tech.ec.europa.eu"), Duration.ofMillis(10)),
        new AdapterContext(Path.of("reports"), false, Map.of())));
    assertThat(blocked.getMessage()).contains("--allow-production");
  }

  @Test
  void retriesOnceWhenTheServerClosedAReusedTcpConnection() throws Exception {
    // Answers the first query on each connection and closes the connection on the second, the way
    // a server that closes idle connections looks to a resolver that reuses them.
    java.util.concurrent.atomic.AtomicInteger connections = new java.util.concurrent.atomic.AtomicInteger();
    try (java.net.ServerSocket server = new java.net.ServerSocket(
        0, 10, java.net.InetAddress.getLoopbackAddress())) {
      Thread acceptor = Thread.ofVirtual().start(() -> {
        while (!server.isClosed()) {
          try {
            java.net.Socket socket = server.accept();
            connections.incrementAndGet();
            Thread.ofVirtual().start(() -> answerFirstQueryOnly(socket));
          } catch (java.io.IOException closed) {
            return;
          }
        }
      });
      DnsAdapter adapter = new DnsAdapter();
      TargetConfig target = new TargetConfig("dns",
          URI.create("dns://127.0.0.1:" + server.getLocalPort()), Map.of());
      for (int i = 0; i < 3; i++) {
        var result = adapter.execute(target, new AdapterRequest("dns.lookup",
            Map.of("name", "lab" + i + ".sml.test", "type", "A", "tcp", "true"), Duration.ofSeconds(3)),
            new AdapterContext(Path.of("reports"), false, Map.of()));
        assertThat(result.outcome()).isEqualTo("SUCCESS");
      }
      assertThat(connections.get()).isEqualTo(3);
      server.close();
      acceptor.join(1000);
    }
  }

  private static void answerFirstQueryOnly(java.net.Socket socket) {
    try (socket;
        var input = new java.io.DataInputStream(socket.getInputStream());
        var output = new java.io.DataOutputStream(socket.getOutputStream())) {
      org.xbill.DNS.Message query = new org.xbill.DNS.Message(
          input.readNBytes(input.readUnsignedShort()));
      org.xbill.DNS.Message response = new org.xbill.DNS.Message(query.getHeader().getID());
      response.getHeader().setFlag(org.xbill.DNS.Flags.QR);
      response.addRecord(query.getQuestion(), org.xbill.DNS.Section.QUESTION);
      response.addRecord(new org.xbill.DNS.ARecord(query.getQuestion().getName(),
          org.xbill.DNS.DClass.IN, 30, java.net.InetAddress.getLoopbackAddress()),
          org.xbill.DNS.Section.ANSWER);
      byte[] wire = response.toWire();
      output.writeShort(wire.length);
      output.write(wire);
      output.flush();
      input.readUnsignedShort();
    } catch (java.io.IOException ignored) {
      // The second query on this connection is answered by closing it.
    }
  }
}
