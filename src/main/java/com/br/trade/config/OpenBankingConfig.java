package com.br.trade.config;

import com.br.trade.client.OpenBankingClient;
import java.time.Duration;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(OpenBankingProperties.class)
public class OpenBankingConfig {

    /** 빈 연결 기다리기부터 본문을 다 받을 때까지의 전체 기한. OpenBankingClient가 건다. 넘으면 결과 모름(P2)이다. */
    public static final Duration TOTAL_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration POOL_WAIT_TIMEOUT = Duration.ofMillis(200);
    private static final Duration CONNECT_TIMEOUT = Duration.ofMillis(300);
    /** 부르는 주소가 오픈뱅킹 하나라 주소별 · 전체가 같다. 기본값은 주소별 5개다. */
    static final int MAX_CONNECTIONS = 20;

    /** Boot가 준 builder(호출 기록 자동)에 연결 설정만 더한다. */
    @Bean
    OpenBankingClient openBankingClient(RestClient.Builder builder, OpenBankingProperties properties) {
        return new OpenBankingClient(builder.requestFactory(requestFactory()), properties);
    }

    /** 연결 풀이 다 찼을 때 빈 연결을 기다리는 시간(기본 3분)과 응답 대기를 막는다. */
    static HttpComponentsClientHttpRequestFactory requestFactory() {
        HttpComponentsClientHttpRequestFactory requestFactory =
                new HttpComponentsClientHttpRequestFactory(httpClient());
        requestFactory.setConnectionRequestTimeout(POOL_WAIT_TIMEOUT);
        requestFactory.setReadTimeout(TOTAL_TIMEOUT);
        return requestFactory;
    }

    /**
     * 자동 재시도 끔(P2: 응답이 없으면 다시 보내지 않고 거래번호로 조회한다). JVM 전체 옵션이 아니라 이 연결기에만 건다.
     * 리다이렉트를 따라가면 X-API-Key가 다른 주소로 나가므로 따르지 않는다.
     */
    static CloseableHttpClient httpClient() {
        return HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(Timeout.of(CONNECT_TIMEOUT))
                                .build())
                        .setMaxConnPerRoute(MAX_CONNECTIONS)
                        .setMaxConnTotal(MAX_CONNECTIONS)
                        .build())
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .build();
    }
}
