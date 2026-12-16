package com.innocodes.payflow.wallet.paystack.infrastructure;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class WebhookVerifier {
  final String signing, key;
  final boolean legacy;
  final Clock clock;

  @org.springframework.beans.factory.annotation.Autowired
  public WebhookVerifier(
      @Value("${payflow.provider.signing-secret:}") String signing,
      @Value("${payflow.provider.secret-key:}") String key,
      @Value("${payflow.provider.legacy-webhook-enabled:false}") boolean legacy,
      @Value("${payflow.provider.mode:fake}") String mode) {
    this(signing, key, legacy, mode, Clock.systemUTC());
  }

  WebhookVerifier(String signing, String key, boolean legacy, String mode, Clock clock) {
    this.signing = signing;
    this.key = key;
    this.legacy = legacy && "paystack-test".equals(mode);
    this.clock = clock;
  }

  public void verify(byte[] body, String modern, String old) {
    if (modern != null) {
      if (!signing.startsWith("whsec_")) throw denied();
      try {
        String timestamp = null;
        var signatures = new ArrayList<String>();
        for (String part : modern.split(",")) {
          var kv = part.trim().split("=", 2);
          if (kv.length != 2) continue;
          if (kv[0].equals("t")) {
            if (timestamp != null) throw denied();
            timestamp = kv[1];
          }
          if (kv[0].equals("v1")) signatures.add(kv[1]);
        }
        if (timestamp == null
            || Math.abs(
                    Math.subtractExact(clock.instant().getEpochSecond(), Long.parseLong(timestamp)))
                > 300) throw denied();
        byte[] prefix = (timestamp + ".").getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[prefix.length + body.length];
        System.arraycopy(prefix, 0, bytes, 0, prefix.length);
        System.arraycopy(body, 0, bytes, prefix.length, body.length);
        byte[] expected = hmac(signing, bytes);
        for (String signature : signatures) {
          String[] pair = signature.split(":", 2);
          if (pair.length == 2 && pair[0].startsWith("whk_") && equal(expected, pair[1])) return;
        }
      } catch (RuntimeException invalid) {
        throw denied();
      }
      throw denied();
    }
    if (legacy && key.startsWith("sk_test_") && old != null && equal(hmac(key, body), old)) return;
    throw denied();
  }

  static byte[] hmac(String key, byte[] body) {
    try {
      Mac m = Mac.getInstance("HmacSHA512");
      m.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
      return m.doFinal(body);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static boolean equal(byte[] expected, String hex) {
    try {
      return hex.matches("[a-f0-9]{128}")
          && MessageDigest.isEqual(expected, HexFormat.of().parseHex(hex));
    } catch (RuntimeException e) {
      return false;
    }
  }

  static DomainFailure denied() {
    return new DomainFailure(HttpStatus.UNAUTHORIZED, "INVALID_WEBHOOK_SIGNATURE");
  }
}
