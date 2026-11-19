package com.innocodes.payflow.wallet.shared.domain;

import org.springframework.http.HttpStatus;

public class DomainFailure extends RuntimeException {
  public final HttpStatus status;
  public final String code;

  public DomainFailure(HttpStatus status, String code) {
    super(code);
    this.status = status;
    this.code = code;
  }

  public static DomainFailure conflict(String code) {
    return new DomainFailure(HttpStatus.CONFLICT, code);
  }

  public static DomainFailure denied() {
    return new DomainFailure(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
  }
}
