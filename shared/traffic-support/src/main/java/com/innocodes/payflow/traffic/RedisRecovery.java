package com.innocodes.payflow.traffic;

/** Atomic quarantine after loss of Redis velocity and rate-limit state. */
public final class RedisRecovery {
  private RedisRecovery() {}

  public static String lua(int enabledArg, int secondsArg, String waitingResult) {
    return ("if ARGV[%d]=='true' and redis.call('GET','payflow:v1:critical:ready')~='v1' then "
        + "local now=tonumber(redis.call('TIME')[1]); "
        + "local since=tonumber(redis.call('GET','payflow:v1:critical:since')); "
        + "if not since then redis.call('SET','payflow:v1:critical:since',now); return %s end; "
        + "if now-since<tonumber(ARGV[%d]) then return %s end; "
        + "redis.call('SET','payflow:v1:critical:ready','v1'); "
        + "redis.call('DEL','payflow:v1:critical:since'); end; ")
        .formatted(enabledArg, waitingResult, secondsArg, waitingResult);
  }
}
