package com.tools0.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class DeploymentLlmPropertiesTest {

    @Test
    void onlyAllThreeOfBaseUrlModelAndKeyDecideTheModel() {
        assertThat(new DeploymentLlmProperties("https://gw/v1", "m", "k", null, null).configured()).isTrue();

        DeploymentLlmProperties noKey = new DeploymentLlmProperties("https://gw/v1", "m", " ", null, null);
        assertThat(noKey.configured()).isFalse();
        assertThat(noKey.partlyConfigured()).isTrue();

        assertThat(DeploymentLlmProperties.NONE.configured()).isFalse();
        assertThat(DeploymentLlmProperties.NONE.partlyConfigured()).isFalse();
        assertThat(new DeploymentLlmProperties("", "", "", null, null).partlyConfigured()).isFalse();
    }

    @Test
    void missingPricesCountAsZero() {
        DeploymentLlmProperties p = new DeploymentLlmProperties("u", "m", "k", null, new BigDecimal("10"));
        assertThat(p.inputPrice()).isEqualByComparingTo("0");
        assertThat(p.outputPrice()).isEqualByComparingTo("10");
    }
}
