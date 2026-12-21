package com.innocodes.payflow.wallet.paystack;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;

public interface PaystackProvider {
  record Initialized(String reference, String authorizationUrl, boolean simulated) {}

  record Result(
      String reference,
      long amountMinor,
      String currency,
      String status,
      String integration,
      String email,
      String providerId,
      boolean simulated) {}

  Initialized initialize(String reference, long amountMinor, String email);

  Result verify(String reference);

  record Recipient(String code, String accountName, String bankCode, String last4) {}

  /** Result of a bank name enquiry: who owns this account number at this bank. */
  record BankAccount(String accountNumber, String bankCode, String accountName, boolean simulated) {}

  default BankAccount resolveAccount(String account, String bank) {
    throw new DomainFailure(
        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "ACCOUNT_LOOKUP_NOT_CONFIGURED");
  }

  record Transfer(
      String reference,
      long amountMinor,
      String currency,
      String recipientCode,
      String status,
      String transferCode,
      String integration,
      boolean testDomain) {}

  default boolean payoutsEnabled() {
    return false;
  }

  default Recipient createRecipient(String account, String bank) {
    throw payoutUnavailable();
  }

  default Transfer initiateTransfer(String reference, long amount, String recipient) {
    throw payoutUnavailable();
  }

  default Transfer verifyTransfer(String reference) {
    throw payoutUnavailable();
  }

  private static DomainFailure payoutUnavailable() {
    return new DomainFailure(
        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "PAYOUT_PROVIDER_NOT_CONFIGURED");
  }

  default boolean simulated() {
    return false;
  }
}
