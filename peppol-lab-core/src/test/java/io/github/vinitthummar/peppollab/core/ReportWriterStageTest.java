package io.github.vinitthummar.peppollab.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ReportWriterStageTest {
  @Test
  void theLabsOwnInboxIsNotTheDeliveryHop() {
    assertThat(ReportWriter.stage("as4.send")).isEqualTo("as4");
    assertThat(ReportWriter.stage("as4.receiver.describe")).isEqualTo("as4");
    assertThat(ReportWriter.stage("as4.inbox.open")).isEqualTo("as4-inbox");
    assertThat(ReportWriter.stage("as4.inbox.await-mls")).isEqualTo("as4-inbox");
    assertThat(ReportWriter.stage("document.validate")).isEqualTo("validation");
    assertThat(ReportWriter.stage(null)).isEqualTo("other");
  }
}
