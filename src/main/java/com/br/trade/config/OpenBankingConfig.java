package com.br.trade.config;

import com.br.trade.client.OpenBankingClient;
import java.time.Duration;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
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

    /** 계획서 기준 이체 2초 제한. 넘으면 결과 모름(P2)으로 보고 거래번호로 조회한다. */
    static final Duration TIMEOUT = Duration.ofSeconds(2);

    /** Boot가 준 builder(호출 기록 자동)에 시간 제한과 재시도 없음만 더한다. */
    @Bean
    OpenBankingClient openBankingClient(RestClient.Builder builder, OpenBankingProperties properties) {
        return new OpenBankingClient(builder.requestFactory(requestFactory()), properties);
    }

    /** 응답 대기와, 연결 풀이 다 찼을 때 빈 연결을 기다리는 시간(기본 3분)도 2초로 막는다. */
    static HttpComponentsClientHttpRequestFactory requestFactory() {
        HttpComponentsClientHttpRequestFactory requestFactory =
                new HttpComponentsClientHttpRequestFactory(httpClient(SystemDefaultDnsResolver.INSTANCE));
        requestFactory.setConnectionRequestTimeout(TIMEOUT);
        requestFactory.setReadTimeout(TIMEOUT);
        return requestFactory;
    }

    /**
     * 연결 2초, 자동 재시도 끔(P2: 응답이 없으면 다시 보내지 않고 거래번호로 조회한다).
     * JVM 전체 옵션이 아니라 이 연결기에만 건다. dnsResolver는 테스트에서 연결 시도 횟수를 세려고 받는다.
     */
    static CloseableHttpClient httpClient(DnsResolver dnsResolver) {
        return HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(dnsResolver)
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(Timeout.of(TIMEOUT))
                                .build())
                        .build())
                .disableAutomaticRetries()
                .build();
    }
}
