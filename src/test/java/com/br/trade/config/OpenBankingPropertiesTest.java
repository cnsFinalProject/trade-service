package com.br.trade.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.trade.dto.openbanking.OpenBankingMode;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class OpenBankingPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(OpenBankingConfig.class);

    @Test
    void 모드를_주지_않으면_MOCK으로_뜬다() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(OpenBankingProperties.class).mode()).isEqualTo(OpenBankingMode.MOCK);
        });
    }

    @Test
    void TESTBED_모드면_서버가_시작할_때_멈춘다() {
        contextRunner.withPropertyValues("br.openbanking.mode=TESTBED")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("TESTBED"));
    }
}
