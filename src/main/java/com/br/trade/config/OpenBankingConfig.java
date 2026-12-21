package com.br.trade.config;

import com.br.trade.client.OpenBankingClient;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(OpenBankingProperties.class)
public class OpenBankingConfig {

    /** 계획서 기준 이체 2초 제한. 넘으면 결과 모름(P2)으로 보고 거래번호로 조회한다. */
    static final Duration TIMEOUT = Duration.ofSeconds(2);

    /**
     * Boot가 준 builder(호출 기록 자동)에 시간 제한만 더한다.
     * JDK HttpClient는 POST를 스스로 다시 보내지 않는다(HttpURLConnection은 다시 보낼 수 있어 쓰지 않는다). 재시도 없음.
     */
    @Bean
    OpenBankingClient openBankingClient(RestClient.Builder builder, OpenBankingProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(TIMEOUT);
        return new OpenBankingClient(builder.requestFactory(requestFactory), properties);
    }
}
