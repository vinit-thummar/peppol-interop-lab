package io.github.vinitthummar.peppollab.adapters;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vinitthummar.peppollab.api.AdapterContext;
import io.github.vinitthummar.peppollab.api.AdapterRequest;
import io.github.vinitthummar.peppollab.api.AdapterResult;
import io.github.vinitthummar.peppollab.api.TargetConfig;
import io.github.vinitthummar.peppollab.core.EphemeralPki;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class As4ReceiverDescribeTest {
  @Test
  void describesOnlyThePublicEndpointAndCertificateOfTheReceivingAp() throws Exception {
    try (EphemeralPki pki = EphemeralPki.create()) {
      AdapterContext context = new AdapterContext(Path.of("reports"), false, pki.runtimeValues());
      TargetConfig fixture = new TargetConfig(
          "direct-as4", URI.create("http://127.0.0.1:4711"), Map.of());

      AdapterResult result = new DirectAs4Adapter().execute(fixture,
          new AdapterRequest(DirectAs4Adapter.DESCRIBE_ACTION, Map.of(), Duration.ofSeconds(1)),
          context);

      byte[] certificate = pki.receiverCertificate().getEncoded();
      assertThat(result.outcome()).isEqualTo("SUCCESS");
      assertThat(result.outputs())
          .containsEntry("endpointUrl", "http://127.0.0.1:4711")
          .containsEntry("transportProfile", "peppol-transport-as4-v2_0")
          .containsEntry("receiverCertificateBase64", Base64.getEncoder().encodeToString(certificate))
          .containsEntry("receiverCertificateSha256", PeppolBusinessEnvelope.sha256(certificate))
          .hasSize(4);
      assertThat(result.body()).doesNotContain("PRIVATE", "BEGIN");

      TargetConfig realAp = new TargetConfig("direct-as4", URI.create("https://ap.example.test"),
          Map.of("endpointPath", "/as4", "receiverCertificate",
              pki.receiverCertificatePath().toString()));
      assertThat(new DirectAs4Adapter().execute(realAp,
          new AdapterRequest(DirectAs4Adapter.DESCRIBE_ACTION, Map.of(), Duration.ofSeconds(1)),
          new AdapterContext(Path.of("reports"), false, Map.of())).outputs())
          .containsEntry("endpointUrl", "https://ap.example.test/as4");
    }
  }
}
