package io.github.vinitthummar.peppollab.api;

/** Capabilities advertised by a target adapter. */
public enum Capability {
  DNS_LOOKUP,
  SMP_LOOKUP,
  SMP_PROVISION,
  AS4_SEND,
  AS4_RECEIVE,
  AP_SUBMIT,
  TRANSACTION_STATUS,
  EVIDENCE,
  FAULT_INJECTION,
  DOCUMENT_VALIDATION
}
