package com.br.trade.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.br.trade.config.OpenBankingConfig;
import com.br.trade.service.TransferSendService;
import com.br.trade.service.TransferService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** 리스너를 켜고 끄는 설정. 기본 설정(application.yaml)에서 꺼져 있는지는 TradeServiceApplicationTests에서 본다. */
class DisburseRequestedListenerConditionTest {

    private static final String FAKE_URL = "http://localhost:9999";
    private static final String FAKE_KEY = "fake-test-key-0000";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(RestClient.Builder.class, RestClient::builder)
            .withBean(TransferService.class, () -> mock(TransferService.class))
            .withBean(TransferSendService.class, () -> mock(TransferSendService.class))
            .withBean(JsonMapper.class, JsonMapper::shared)
            .withUserConfiguration(OpenBankingConfig.class, DisburseRequestedListener.class);

    @Test
    void 켜면_리스너가_있다() {
        run("true", FAKE_URL, FAKE_KEY)
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(DisburseRequestedListener.class));
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = {"false", ""}) // .env.example을 그대로 쓰면 빈 값이다
    void 켜지_않으면_주소와_키가_비어_있어도_리스너_없이_시작한다(String enabled) {
        run(enabled, "", "")
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(DisburseRequestedListener.class));
    }

    @ParameterizedTest(name = "[{index}]")
    @CsvSource({"' ', " + FAKE_KEY, FAKE_URL + ", ' '", "'', ''"})
    void 켰는데_주소나_키가_비어_있으면_설정_이름만_알리고_서버가_시작할_때_멈춘다(String baseUrl, String apiKey) {
        run("true", baseUrl, apiKey).run(context -> assertThat(context).hasFailed()
                .getFailure().rootCause()
                .hasMessageContainingAll("DISBURSE_LISTENER_ENABLED", "OPENBANKING_BASE_URL", "OPENBANKING_API_KEY")
                .hasMessageNotContainingAny(FAKE_URL, FAKE_KEY));
    }

    private ApplicationContextRunner run(String enabled, String baseUrl, String apiKey) {
        return contextRunner.withPropertyValues("br.transfer.disburse-listener-enabled=" + enabled,
                "br.openbanking.base-url=" + baseUrl, "br.openbanking.api-key=" + apiKey);
    }
}
