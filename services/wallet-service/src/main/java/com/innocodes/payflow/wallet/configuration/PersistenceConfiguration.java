package com.innocodes.payflow.wallet.configuration;

import com.zaxxer.hikari.*;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;

/** A separate bounded audit pool prevents REQUIRES_NEW starvation under competing spends. */
@Configuration(proxyBeanMethods = false)
public class PersistenceConfiguration {
  @Bean
  @Primary
  DataSource dataSource(
      @Value("${spring.datasource.url}") String url,
      @Value("${spring.datasource.username}") String user,
      @Value("${spring.datasource.password}") String password) {
    return pool(url, user, password, 10, "wallet-financial");
  }

  @Bean
  DataSource auditDataSource(
      @Value("${spring.datasource.url}") String url,
      @Value("${spring.datasource.username}") String user,
      @Value("${spring.datasource.password}") String password) {
    return pool(url, user, password, 2, "wallet-risk-audit");
  }

  static DataSource pool(String url, String user, String password, int maximum, String name) {
    var c = new HikariConfig();
    c.setJdbcUrl(url);
    c.setUsername(user);
    c.setPassword(password);
    c.setMaximumPoolSize(maximum);
    c.setMinimumIdle(0);
    c.setConnectionTimeout(3000);
    c.setPoolName(name);
    return new HikariDataSource(c);
  }

  @Bean
  @Primary
  JdbcTemplate jdbcTemplate(@Qualifier("dataSource") DataSource source) {
    return new JdbcTemplate(source);
  }

  @Bean
  JdbcTemplate auditJdbc(@Qualifier("auditDataSource") DataSource source) {
    return new JdbcTemplate(source);
  }

  @Bean
  @Primary
  JdbcTransactionManager transactionManager(@Qualifier("dataSource") DataSource source) {
    return new JdbcTransactionManager(source);
  }

  @Bean
  JdbcTransactionManager auditTransactionManager(@Qualifier("auditDataSource") DataSource source) {
    return new JdbcTransactionManager(source);
  }
}
