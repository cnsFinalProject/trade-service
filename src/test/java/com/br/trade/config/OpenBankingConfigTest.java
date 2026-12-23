package com.br.trade.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.core5.http.ConnectionRequestTimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

class OpenBankingConfigTest {

    @Test
    void 연결된_뒤_응답_없이_끊겨도_다시_보내지_않는다() throws Exception {
        // 기본 설정이면 이 경우(GET, 응답 없음) 한 번 더 보낸다. 재시도를 꺼야 1번이다
        AtomicInteger accepted = new AtomicInteger();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread acceptor = Thread.ofVirtual().start(() -> {
                while (!server.isClosed()) {
                    try (Socket ignored = server.accept()) {
                        accepted.incrementAndGet();
                    } catch (IOException e) {
                        return;
                    }
                }
            });

            assertThatThrownBy(() -> restClient().get()
                    .uri("http://127.0.0.1:" + server.getLocalPort() + "/v2.0/bank/status")
                    .retrieve().toBodilessEntity())
                    .isInstanceOf(ResourceAccessException.class);

            assertThat(accepted.get()).isEqualTo(1);
            server.close();
            acceptor.join();
        }
    }

    @Test
    @Timeout(10)
    void 연결_풀이_다_차면_기본_3분이_아니라_2초만_기다리고_실패한다() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, 1);
            exchange.getResponseBody().write('x');
            exchange.close();
        });
        server.start();
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v2.0/bank/status");
        HttpComponentsClientHttpRequestFactory requestFactory = OpenBankingConfig.requestFactory();
        try {
            // 응답 본문을 읽지도 닫지도 않으면 연결이 풀로 돌아가지 않는다
            for (int i = 0; i < PoolingHttpClientConnectionManager.DEFAULT_MAX_CONNECTIONS_PER_ROUTE; i++) {
                requestFactory.createRequest(uri, HttpMethod.GET).execute();
            }

            long startedAt = System.nanoTime();
            assertThatThrownBy(() -> requestFactory.createRequest(uri, HttpMethod.GET).execute())
                    .isInstanceOf(ConnectionRequestTimeoutException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
                    .isGreaterThanOrEqualTo(Duration.ofMillis(1500))
                    .isLessThan(Duration.ofMillis(3500));
        } finally {
            requestFactory.destroy();
            server.stop(0);
        }
    }

    private static RestClient restClient() {
        return RestClient.builder()
                .requestFactory(new HttpComponentsClientHttpRequestFactory(OpenBankingConfig.httpClient()))
                .build();
    }
}
