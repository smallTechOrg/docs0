package com.tools0.tenant;

import java.math.BigDecimal;

/**
 * One company served by this deployment.
 *
 * @param monthlyBudgetUsd the tenant's own monthly cap, or null to use the global default
 * @param status           ACTIVE or SUSPENDED
 */
public record Tenant(long id, String slug, String name, String slackTeamId, BigDecimal monthlyBudgetUsd,
                     String status) {

    public static final String ACTIVE = "ACTIVE";
    public static final String SUSPENDED = "SUSPENDED";

    public boolean active() {
        return !SUSPENDED.equals(status);
    }
}
