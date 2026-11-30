package com.tools0.budget;

import com.tools0.config.Tools0Properties;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Enforces each tenant's hard monthly spend cap, based on the logged cost of every interaction and every other model call. */
@Service
public class BudgetService {

    private final JdbcClient jdbc;
    private final Tools0Properties props;
    private final Clock clock;

    @Autowired
    public BudgetService(JdbcClient jdbc, Tools0Properties props, Clock clock) {
        this.jdbc = jdbc;
        this.props = props;
        this.clock = clock;
    }

    public BudgetService(JdbcClient jdbc, Tools0Properties props) {
        this(jdbc, props, Clock.systemUTC());
    }

    /** Spend so far in the current calendar month (UTC), in USD: questions plus the other model calls. */
    public BigDecimal spentThisMonth(long tenantId) {
        return questionSpentThisMonth(tenantId).add(otherSpentThisMonth(tenantId));
    }

    /** This month's cost of answering questions (the interaction log). */
    public BigDecimal questionSpentThisMonth(long tenantId) {
        return jdbc.sql("""
                        SELECT coalesce(sum(cost_usd), 0) FROM interaction
                        WHERE tenant_id = :tenantId AND created_at >= :monthStart
                        """)
                .param("tenantId", tenantId)
                .param("monthStart", monthStart())
                .query(BigDecimal.class)
                .single();
    }

    /** This month's cost of model calls that are not a question: repeat-question checks, themes. */
    public BigDecimal otherSpentThisMonth(long tenantId) {
        return jdbc.sql("""
                        SELECT coalesce(sum(cost_usd), 0) FROM usage_log
                        WHERE tenant_id = :tenantId AND created_at >= :monthStart
                        """)
                .param("tenantId", tenantId)
                .param("monthStart", monthStart())
                .query(BigDecimal.class)
                .single();
    }

    private java.time.OffsetDateTime monthStart() {
        return LocalDate.now(clock.withZone(ZoneOffset.UTC)).withDayOfMonth(1).atStartOfDay().atOffset(ZoneOffset.UTC);
    }

    /**
     * The tenant's monthly cap in USD, or null when uncapped: the tenant's own limit when it has one (0 means no
     * budget at all: every question is refused), otherwise (no own limit, null) the global default
     * ({@code TOOLS0_MONTHLY_BUDGET_USD}).
     */
    public BigDecimal monthlyCap(long tenantId) {
        BigDecimal own = jdbc.sql("SELECT monthly_budget_usd FROM tenant WHERE id = :tenantId")
                .param("tenantId", tenantId)
                .query(BigDecimal.class)
                .optional()
                .orElse(null);
        if (own != null && own.signum() >= 0) {
            return own;
        }
        return props.budget().capped() ? props.budget().monthlyUsd() : null;
    }

    /** True when the tenant's cap is set and this month's spend has reached it. New questions must be refused. */
    public boolean exhausted(long tenantId) {
        BigDecimal cap = monthlyCap(tenantId);
        return cap != null && spentThisMonth(tenantId).compareTo(cap) >= 0;
    }
}
