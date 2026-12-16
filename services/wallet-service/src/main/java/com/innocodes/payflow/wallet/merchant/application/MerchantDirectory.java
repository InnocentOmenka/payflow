package com.innocodes.payflow.wallet.merchant.application;

import com.innocodes.payflow.wallet.customer.application.CustomerService;
import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Admin-curated directory that maps a public merchant code to a wallet that may receive merchant
 * payments. Only administrators create mappings; customers can only resolve active ones.
 * Eligibility is checked again when a payment is submitted (see WalletOperations.transfer).
 */
@Service
public class MerchantDirectory {
  final JdbcTemplate db;
  final CustomerService customers;

  public MerchantDirectory(JdbcTemplate db, CustomerService customers) {
    this.db = db;
    this.customers = customers;
  }

  /** Maps a code to an active NGN wallet. An admin may not map a wallet they own. */
  @Transactional
  public Map<String, Object> map(Jwt admin, String code, String displayName, UUID wallet) {
    String normalized = code.toUpperCase(Locale.ROOT);
    var owner =
        db.queryForList(
            "SELECT c.id,c.issuer,c.subject FROM wallets w JOIN customers c ON c.id=w.customer_id"
                + " WHERE w.id=? AND w.status='ACTIVE' AND w.currency='NGN' AND c.status='ACTIVE'",
            wallet);
    if (owner.size() != 1) throw DomainFailure.denied();
    var row = owner.getFirst();
    if (admin.getIssuer().toString().equals(row.get("issuer"))
        && admin.getSubject().equals(row.get("subject")))
      throw DomainFailure.conflict("SELF_MAPPING_FORBIDDEN");
    // Unique constraints reject a reused code or an already-mapped wallet with 409.
    db.update(
        "INSERT INTO merchant_wallets(merchant_id,customer_id,wallet_id,status,code,display_name)"
            + " VALUES(?,?,?,'ACTIVE',?,?)",
        UUID.randomUUID(),
        row.get("id"),
        wallet,
        normalized,
        displayName);
    customers.audit(admin.getSubject(), "MERCHANT_MAPPED", normalized);
    return view(normalized);
  }

  @Transactional
  public Map<String, Object> status(Jwt admin, String code, String status) {
    if (!Set.of("ACTIVE", "SUSPENDED").contains(status))
      throw DomainFailure.conflict("INVALID_STATUS");
    String normalized = code.toUpperCase(Locale.ROOT);
    if (db.update("UPDATE merchant_wallets SET status=? WHERE code=?", status, normalized) != 1)
      throw DomainFailure.denied();
    customers.audit(admin.getSubject(), "MERCHANT_" + status, normalized);
    return view(normalized);
  }

  /**
   * Customer lookup. Unknown, suspended, ineligible and self-owned merchants all return the same
   * concealed 404, so the directory cannot be probed for inactive merchants.
   */
  @Transactional(readOnly = true)
  public Map<String, Object> resolve(Jwt payer, String code) {
    UUID customer = customers.id(payer, true);
    var rows =
        db.queryForList(
            "SELECT m.code,m.display_name,m.wallet_id AS destination_wallet FROM merchant_wallets m"
                + " JOIN wallets w ON w.id=m.wallet_id JOIN customers c ON c.id=m.customer_id"
                + " WHERE m.code=? AND m.status='ACTIVE' AND w.status='ACTIVE'"
                + " AND w.currency='NGN' AND c.status='ACTIVE' AND c.id<>?",
            code.toUpperCase(Locale.ROOT),
            customer);
    if (rows.size() != 1) throw DomainFailure.denied();
    return rows.getFirst();
  }

  Map<String, Object> view(String code) {
    return db.queryForMap(
        "SELECT code,display_name,wallet_id,status FROM merchant_wallets WHERE code=?", code);
  }
}
