package com.br.trade.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.trade.dto.openbanking.OpenBankingMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.client.RestClient;

@ExtendWith(OutputCaptureExtension.class)
class OpenBankingPropertiesTest {

    private static final String FAKE_KEY = "fake-test-key-0000";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(RestClient.Builder.class, RestClient::builder)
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

    @Test
    void 주소와_키가_비어_있어도_서버는_켜지고_경고만_남긴다(CapturedOutput output) {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(output).contains("OPENBANKING_BASE_URL").contains("OPENBANKING_API_KEY");
        });
    }

    @Test
    void 주소와_키가_있으면_경고를_남기지_않는다(CapturedOutput output) {
        contextRunner.withPropertyValues(
                        "br.openbanking.base-url=http://localhost:9999",
                        "br.openbanking.api-key=" + FAKE_KEY)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(output).doesNotContain("OPENBANKING_BASE_URL").doesNotContain("OPENBANKING_API_KEY");
                });
    }

    @Test
    void 이용기관코드를_주지_않으면_기본값을_쓴다() {
        contextRunner.withPropertyValues("br.openbanking.org-code=")
                .run(context -> assertThat(context.getBean(OpenBankingProperties.class).orgCode())
                        .isEqualTo("M202612345"));
    }

    @Test
    void 약정계좌를_주지_않으면_가짜_기본값을_쓴다() {
        contextRunner.withPropertyValues("br.openbanking.contract-account-num=")
                .run(context -> assertThat(context.getBean(OpenBankingProperties.class).contractAccountNum())
                        .isEqualTo("0000000000"));
    }

    @Test
    void 이용기관코드가_10자가_아니면_서버가_시작할_때_멈춘다() {
        contextRunner.withPropertyValues("br.openbanking.org-code=M2026")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("org-code"));
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"M2026-1234", "M2026 1234", "m202612345", "M20261234a"})
    void 이용기관코드에_하이픈이나_공백이나_소문자가_있으면_10자여도_서버가_시작할_때_멈춘다(String orgCode) {
        contextRunner.withPropertyValues("br.openbanking.org-code=" + orgCode)
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("org-code"));
    }

    @ParameterizedTest(name = "[{index}]")
    @ValueSource(strings = {
            FAKE_KEY + "\n", FAKE_KEY + "\r\n", FAKE_KEY + " ",
            "\n" + FAKE_KEY, "\r\n" + FAKE_KEY, " " + FAKE_KEY,
            " \r\n" + FAKE_KEY + "\r\n "})
    void 키_앞뒤의_공백과_줄바꿈은_떼고_저장한다(String apiKey) {
        OpenBankingProperties properties = new OpenBankingProperties(null, "http://localhost:9999", apiKey, null, null);

        assertThat(properties.apiKey()).isEqualTo(FAKE_KEY);
    }

    @Test
    void 설정을_문자열로_찍어도_키_값은_나오지_않는다() {
        OpenBankingProperties properties = new OpenBankingProperties(null, "http://localhost:9999", FAKE_KEY, null, "1234567890");

        assertThat(properties.toString()).doesNotContain(FAKE_KEY, "1234567890").contains("****");
    }
}
