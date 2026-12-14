package com.ai.assistant.config;

/**
 * The role names used in access rules. They match the {@code role} values in the accounts
 * configuration, without the {@code ROLE_} prefix that Spring Security adds.
 */
public final class Roles {

  public static final String USER = "USER";
  public static final String IT_SUPPORT = "IT_SUPPORT";
  public static final String IT_ADMIN = "IT_ADMIN";
  public static final String ADMIN = "ADMIN";

  private Roles() {
  }
}
