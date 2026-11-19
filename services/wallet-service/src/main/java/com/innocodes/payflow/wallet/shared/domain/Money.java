package com.innocodes.payflow.wallet.shared.domain;

import java.math.BigDecimal;
import org.springframework.http.HttpStatus;

public final class Money {
  private Money() {}

  public static long minor(BigDecimal amount) {
    try {
      if (amount == null || amount.signum() <= 0 || amount.scale() > 2)
        throw new ArithmeticException();
      return amount.movePointRight(2).longValueExact();
    } catch (ArithmeticException e) {
      throw new DomainFailure(HttpStatus.BAD_REQUEST, "INVALID_NGN_AMOUNT");
    }
  }

  public static BigDecimal major(long amount) {
    return BigDecimal.valueOf(amount, 2);
  }
}
