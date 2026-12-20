package io.github.vinitthummar.peppollab.adapters;

import com.helger.peppolid.IParticipantIdentifier;
import com.helger.peppolid.factory.PeppolIdentifierFactory;
import com.helger.smpclient.url.dns.PeppolNaptrURLProvider;
import io.github.vinitthummar.peppollab.api.AdapterContext;
import io.github.vinitthummar.peppollab.api.AdapterException;
import io.github.vinitthummar.peppollab.api.AdapterRequest;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.Capability;
import io.github.vinitthummar.peppollab.api.DoctorCheck;
import io.github.vinitthummar.peppollab.api.Evidence;
import io.github.vinitthummar.peppollab.api.TargetAdapter;
import io.github.vinitthummar.peppollab.api.TargetConfig;
import io.github.vinitthummar.peppollab.core.DnsFixture;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.xbill.DNS.DClass;
import org.xbill.DNS.Message;
import org.xbill.DNS.NAPTRRecord;
import org.xbill.DNS.Name;
import org.xbill.DNS.Rcode;
import org.xbill.DNS.Record;
import org.xbill.DNS.Section;
import org.xbill.DNS.SimpleResolver;
import org.xbill.DNS.Type;
import org.xbill.DNS.Update;

/**
 * DNS wire adapter used for dynamic-discovery and resolver failure scenarios.
 *
 * <p>{@code dns.lookup} queries a resolver. {@code dns.naptr.publish} registers a participant's
 * U-NAPTR record with an RFC 2136 UPDATE, as an SML does, so a scenario can route discovery to a
 * real SMP. Publishing is limited to loopback laboratory DNS servers and laboratory zones, and
 * published names are removed again during cleanup. A target may opt in to mirroring the Peppol
 * TEST SML zone in the laboratory DNS fixture; the production zone is never allowed.
 */
public final class DnsAdapter implements TargetAdapter {
  public static final String PUBLISH_ACTION = "dns.naptr.publish";
  private static final Set<String> PRODUCTION_SUFFIXES =
      Set.of("prod.tech.peppol.org", "edelivery.tech.ec.europa.eu");
  /** Real Peppol SML zones, production and test alike: the lab never writes to them. */
  private static final Set<String> NEVER_PUBLISH_SUFFIXES =
      Set.of("tech.peppol.org", "edelivery.tech.ec.europa.eu");

  private final Set<Published> published = ConcurrentHashMap.newKeySet();

  @Override
  public String id() {
    return "dns";
  }

  @Override
  public Set<Capability> capabilities(TargetConfig target) {
    return Set.of(Capability.DNS_LOOKUP, Capability.FAULT_INJECTION, Capability.EVIDENCE);
  }

  @Override
  public List<DoctorCheck> doctor(TargetConfig target, AdapterContext context) {
    URI endpoint = target.baseUrl();
    boolean valid = endpoint != null && endpoint.getHost() != null;
    DoctorCheck address = new DoctorCheck(
        "DNS resolver",
        valid,
        valid ? endpoint.toString() : "DNS resolver must include a host");
    if (!valid) return List.of(address);

    try {
      AdapterResult result = execute(
          target,
          new AdapterRequest(
              "dns.lookup", Map.of("name", "ok.sml.test", "type", "NAPTR"),
              Duration.ofSeconds(3)),
          context);
      boolean responded = result.statusCode() != null;
      return List.of(
          address,
          new DoctorCheck(
              "DNS connectivity",
              responded,
              responded ? "resolver responded with " + result.outcome() : result.body()));
    } catch (AdapterException ex) {
      return List.of(address, new DoctorCheck("DNS connectivity", false, ex.getMessage()));
    }
  }

  @Override
  public AdapterResult execute(TargetConfig target, AdapterRequest request, AdapterContext context)
      throws AdapterException {
    if (PUBLISH_ACTION.equals(request.action())) return publish(target, request);
    if (!"dns.lookup".equals(request.action())) {
      return AdapterResult.skipped("Unsupported DNS action: " + request.action());
    }

    URI endpoint = target.baseUrl();
    if (endpoint == null || endpoint.getHost() == null) {
      throw new AdapterException("DNS target must declare a resolver host", false);
    }
    String queryName = queryName(request.parameters());
    checkQueryName(queryName, context.allowProduction());
    String typeName = AdapterSupport.parameter(request.parameters(), "type", "NAPTR").toUpperCase(Locale.ROOT);
    int type = Type.value(typeName);
    if (type < 0) throw new AdapterException("Unknown DNS record type: " + typeName, false);

    Instant started = Instant.now();
    InetSocketAddress resolverAddress = new InetSocketAddress(
        endpoint.getHost(), endpoint.getPort() > 0 ? endpoint.getPort() : 53);
    try {
      SimpleResolver resolver = new SimpleResolver(resolverAddress);
      resolver.setTimeout(request.timeout());
      boolean tcp = Boolean.parseBoolean(
          AdapterSupport.parameter(request.parameters(), "tcp", "false"));
      resolver.setTCP(tcp);
      Name absoluteName = Name.fromString(queryName.endsWith(".") ? queryName : queryName + ".");
      Message query = Message.newQuery(Record.newRecord(absoluteName, type, DClass.IN));
      Message response = sendWithReconnect(resolver, query, tcp);
      Duration duration = Duration.between(started, Instant.now());
      int rcode = response.getRcode();
      String outcome = switch (rcode) {
        case Rcode.NOERROR -> "SUCCESS";
        case Rcode.NXDOMAIN -> "NXDOMAIN";
        case Rcode.SERVFAIL -> "SERVFAIL";
        default -> "DNS_ERROR";
      };
      String body = response.getSection(Section.ANSWER).stream()
          .map(Record::toString)
          .collect(Collectors.joining("\n"));
      Map<String, String> outputs = new LinkedHashMap<>();
      outputs.put("queryName", absoluteName.toString());
      outputs.put("recordType", typeName);
      outputs.put("rcode", Rcode.string(rcode));
      response.getSection(Section.ANSWER).stream()
          .filter(NAPTRRecord.class::isInstance)
          .map(NAPTRRecord.class::cast)
          .filter(record -> "Meta:SMP".equalsIgnoreCase(record.getService().toString()))
          .map(NAPTRRecord::getRegexp)
          .map(DnsAdapter::naptrReplacement)
          .filter(value -> value != null && !value.isBlank())
          .findFirst()
          .ifPresent(value -> outputs.put("smpBaseUrl", value));
      Evidence evidence = new Evidence(
          "dns.exchange",
          Instant.now(),
          Map.of(
              "queryName", absoluteName.toString(),
              "recordType", typeName,
              "resolver", resolverAddress.toString(),
              "authoritative", response.getHeader().getFlag(org.xbill.DNS.Flags.AA),
              "responseCode", Rcode.string(rcode),
              "answerCount", response.getSection(Section.ANSWER).size()));
      return new AdapterResult(
          outcome,
          rcode,
          body,
          Map.of("DNS-Rcode", Rcode.string(rcode)),
          duration,
          List.of(evidence),
          outputs);
    } catch (IOException ex) {
      if (ex instanceof InterruptedIOException && Thread.currentThread().isInterrupted()) {
        Thread.currentThread().interrupt();
      }
      if (isTimeout(ex)) {
        return new AdapterResult(
            "TIMEOUT",
            null,
            "DNS query timed out",
            Map.of(),
            Duration.between(started, Instant.now()),
            List.of(new Evidence(
                "dns.timeout",
                Instant.now(),
                Map.of("queryName", queryName, "recordType", typeName, "resolver", resolverAddress.toString()))));
      }
      throw new AdapterException("DNS lookup failed: " + describe(ex), ex, true);
    } catch (Exception ex) {
      throw new AdapterException("DNS lookup failed: " + describe(ex), ex, true);
    }
  }

  private AdapterResult publish(TargetConfig target, AdapterRequest request)
      throws AdapterException {
    InetSocketAddress server = laboratoryServer(target);
    String zone = AdapterSupport.parameter(request.parameters(), "smlZone", null);
    if (zone == null || zone.isBlank()) {
      throw new AdapterException(PUBLISH_ACTION + " requires 'smlZone'", false);
    }
    if (matches(zone, NEVER_PUBLISH_SUFFIXES) && !mirrorsPeppolTestZone(target, zone)) {
      throw new AdapterException(
          "Publishing into the Peppol zone '" + zone + "' is never allowed", false);
    }
    if (request.parameters().containsKey("name")) {
      throw new AdapterException(PUBLISH_ACTION + " derives the name from the participant", false);
    }
    if (AdapterSupport.parameter(request.parameters(), "participantValue", null) == null) {
      throw new AdapterException(PUBLISH_ACTION + " requires 'participantValue'", false);
    }
    String smpUrl = AdapterSupport.parameter(request.parameters(), "smpUrl", null);
    URI smp;
    try {
      smp = smpUrl == null ? null : URI.create(smpUrl);
    } catch (IllegalArgumentException ex) {
      smp = null;
    }
    if (smp == null || smp.getHost() == null
        || !("http".equals(smp.getScheme()) || "https".equals(smp.getScheme()))) {
      throw new AdapterException(PUBLISH_ACTION + " requires an absolute http(s) 'smpUrl'", false);
    }

    String recordName = queryName(request.parameters());
    Instant started = Instant.now();
    try {
      Name name = Name.fromString(recordName.endsWith(".") ? recordName : recordName + ".");
      Name zoneName = Name.fromString(zone.endsWith(".") ? zone : zone + ".");
      Update update = new Update(zoneName);
      update.delete(name);
      update.add(new NAPTRRecord(name, DClass.IN, 60, 100, 10, "U", "Meta:SMP",
          "!^.*$!" + smpUrl + "!", Name.root));
      SimpleResolver resolver = new SimpleResolver(server);
      resolver.setTimeout(request.timeout());
      resolver.setTCP(true);
      Message response = resolver.send(update);
      int rcode = response.getRcode();
      if (rcode == Rcode.NOERROR) published.add(new Published(server, zoneName, name));
      Map<String, String> outputs = new LinkedHashMap<>();
      outputs.put("queryName", name.toString());
      outputs.put("smpBaseUrl", smpUrl);
      outputs.put("rcode", Rcode.string(rcode));
      return new AdapterResult(
          rcode == Rcode.NOERROR ? "SUCCESS" : "DNS_ERROR",
          rcode,
          "Published " + name + " NAPTR U Meta:SMP -> " + smpUrl + " (" + Rcode.string(rcode) + ")",
          Map.of("DNS-Rcode", Rcode.string(rcode)),
          Duration.between(started, Instant.now()),
          List.of(new Evidence("dns.publish", Instant.now(), Map.of(
              "queryName", name.toString(),
              "zone", zoneName.toString(),
              "smpBaseUrl", smpUrl,
              "server", server.toString(),
              "responseCode", Rcode.string(rcode)))),
          outputs);
    } catch (IOException ex) {
      throw new AdapterException("DNS publish failed: " + ex.getMessage(), ex, true);
    }
  }

  @Override
  public void cleanup(TargetConfig target, AdapterContext context) throws AdapterException {
    InetSocketAddress server;
    try {
      server = laboratoryServer(target);
    } catch (AdapterException ex) {
      return;
    }
    for (Published record : List.copyOf(published)) {
      if (!record.server().equals(server)) continue;
      try {
        Update update = new Update(record.zone());
        update.delete(record.name());
        SimpleResolver resolver = new SimpleResolver(server);
        resolver.setTimeout(Duration.ofSeconds(3));
        resolver.setTCP(true);
        int rcode = resolver.send(update).getRcode();
        if (rcode != Rcode.NOERROR) {
          throw new AdapterException("DNS cleanup of " + record.name() + " returned "
              + Rcode.string(rcode), true);
        }
        published.remove(record);
      } catch (IOException ex) {
        throw new AdapterException("DNS cleanup of " + record.name() + " failed: "
            + ex.getMessage(), ex, true);
      }
    }
  }

  private static InetSocketAddress laboratoryServer(TargetConfig target) throws AdapterException {
    URI endpoint = target.baseUrl();
    if (endpoint == null || endpoint.getHost() == null) {
      throw new AdapterException("DNS target must declare a resolver host", false);
    }
    InetSocketAddress address = new InetSocketAddress(
        endpoint.getHost(), endpoint.getPort() > 0 ? endpoint.getPort() : 53);
    if (address.getAddress() == null || !address.getAddress().isLoopbackAddress()) {
      throw new AdapterException(
          PUBLISH_ACTION + " only updates loopback laboratory DNS servers, not " + endpoint, false);
    }
    return address;
  }

  private static boolean isProduction(String name) {
    return matches(name, PRODUCTION_SUFFIXES);
  }

  /**
   * The laboratory DNS fixture may mirror the Peppol TEST SML zone for a real Access Point on an
   * isolated network. Only that exact zone, only on a loopback laboratory server (checked before
   * this), and only when the target opts in with {@code mirrorPeppolTestZone: "true"}. The
   * production zone is never allowed.
   */
  private static boolean mirrorsPeppolTestZone(TargetConfig target, String zone) {
    String normalized = zone.toLowerCase(Locale.ROOT);
    if (normalized.endsWith(".")) normalized = normalized.substring(0, normalized.length() - 1);
    return DnsFixture.PEPPOL_TEST_ZONE_NAME.equals(normalized)
        && "true".equals(target.options().get("mirrorPeppolTestZone"));
  }

  private static boolean matches(String name, Set<String> suffixes) {
    String normalized = name.toLowerCase(Locale.ROOT);
    if (normalized.endsWith(".")) normalized = normalized.substring(0, normalized.length() - 1);
    for (String suffix : suffixes) {
      if (normalized.equals(suffix) || normalized.endsWith("." + suffix)) return true;
    }
    return false;
  }

  private record Published(InetSocketAddress server, Name zone, Name name) {}

  /**
   * Uses an explicit {@code name}, or derives the Peppol SML U-NAPTR name of a participant with the
   * reference implementation from peppol-commons (hashed, lower-cased value plus scheme and zone).
   */
  static String queryName(Map<String, Object> parameters) throws AdapterException {
    String participantValue = AdapterSupport.parameter(parameters, "participantValue", null);
    if (participantValue == null) {
      return AdapterSupport.parameter(parameters, "name", "ok.sml.test");
    }
    if (parameters.containsKey("name")) {
      throw new AdapterException("Use either 'name' or 'participantValue', not both", false);
    }
    String scheme = AdapterSupport.parameter(parameters, "participantScheme", "iso6523-actorid-upis");
    String zone = AdapterSupport.parameter(parameters, "smlZone", null);
    if (zone == null || zone.isBlank()) {
      throw new AdapterException("Participant DNS lookup requires 'smlZone'", false);
    }
    IParticipantIdentifier participant =
        PeppolIdentifierFactory.INSTANCE.createParticipantIdentifier(scheme, participantValue);
    if (participant == null) {
      throw new AdapterException(
          "Invalid Peppol participant identifier " + scheme + "::" + participantValue, false);
    }
    try {
      return PeppolNaptrURLProvider.INSTANCE.getDNSNameOfParticipant(participant, zone);
    } catch (RuntimeException ex) {
      throw new AdapterException("Cannot derive the SML DNS name: " + ex.getMessage(), false);
    }
  }

  private static String naptrReplacement(String regexp) {
    if (regexp == null || regexp.length() < 4) return null;
    char separator = regexp.charAt(0);
    int patternEnd = regexp.indexOf(separator, 1);
    if (patternEnd < 0) return null;
    int replacementEnd = regexp.indexOf(separator, patternEnd + 1);
    if (replacementEnd < 0) return null;
    return regexp.substring(patternEnd + 1, replacementEnd);
  }

  private static boolean isTimeout(Throwable failure) {
    for (Throwable current = failure; current != null; current = current.getCause()) {
      if (current instanceof java.net.SocketTimeoutException
          || current instanceof java.util.concurrent.TimeoutException) return true;
    }
    return failure.getMessage() != null
        && failure.getMessage().startsWith("Timed out while trying to resolve");
  }

  private static void checkQueryName(String queryName, boolean allowProduction) throws AdapterException {
    if (!allowProduction && isProduction(queryName)) {
      throw new AdapterException(
          "Production DNS name '" + queryName + "' is blocked; pass --allow-production explicitly",
          false);
    }
  }

  /**
   * dnsjava reuses one TCP connection per server. A server may close an idle connection (RFC 7766,
   * section 6.2.3), and a query sent on it just before dnsjava notices fails with EOF, a reset, or
   * a closed channel. dnsjava fails the query before it drops the connection from its cache, so the
   * retry waits briefly and then opens a fresh connection. A refused connection is not retried.
   */
  static Message sendWithReconnect(SimpleResolver resolver, Message query, boolean tcp)
      throws IOException {
    for (int attempt = 0; ; attempt++) {
      try {
        return resolver.send(query);
      } catch (EOFException | SocketException | java.nio.channels.ClosedChannelException ex) {
        if (!tcp || ex instanceof ConnectException || attempt >= 2) throw ex;
        try {
          Thread.sleep(50L * (attempt + 1));
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new InterruptedIOException("Interrupted before retrying the DNS query");
        }
      }
    }
  }

  private static String describe(Exception ex) {
    String message = ex.getMessage();
    return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
  }
}
