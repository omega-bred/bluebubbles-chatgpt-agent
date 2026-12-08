package io.breland.bbagent.server.admin;

import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;

/** Short account hashes shared by the statistics, usage and subscription views. */
public final class AccountBuckets {
  private static final int PREFIX_LENGTH = 12;

  private AccountBuckets() {}

  public static String fromId(String accountId) {
    return fromHash(DigestUtils.sha256Hex(accountId));
  }

  static String fromHash(String hash) {
    return StringUtils.truncate(hash, PREFIX_LENGTH);
  }
}
