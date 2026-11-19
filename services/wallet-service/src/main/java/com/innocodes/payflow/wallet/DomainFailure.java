package com.innocodes.payflow.wallet;

import org.springframework.http.HttpStatus;

public class DomainFailure extends RuntimeException {
  final HttpStatus status;
  final String code;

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
