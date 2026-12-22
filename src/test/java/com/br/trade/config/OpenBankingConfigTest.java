package com.br.trade.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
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
    void 연결이_거절되면_연결을_한_번만_시도한다() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        CountingDnsResolver dnsResolver = new CountingDnsResolver();

        assertThatThrownBy(() -> restClient(dnsResolver).get()
                .uri("http://127.0.0.1:" + closedPort + "/v2.0/bank/status")
                .retrieve().toBodilessEntity())
                .isInstanceOf(ResourceAccessException.class);

        assertThat(dnsResolver.count.get()).isEqualTo(1);
    }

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

            assertThatThrownBy(() -> restClient(SystemDefaultDnsResolver.INSTANCE).get()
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

            assertThatThrownBy(() -> requestFactory.createRequest(uri, HttpMethod.GET).execute())
                    .isInstanceOf(ConnectionRequestTimeoutException.class);
        } finally {
            requestFactory.destroy();
            server.stop(0);
        }
    }

    private static RestClient restClient(DnsResolver dnsResolver) {
        return RestClient.builder()
                .requestFactory(new HttpComponentsClientHttpRequestFactory(OpenBankingConfig.httpClient(dnsResolver)))
                .build();
    }

    /** 연결을 시도할 때마다 주소를 찾으므로 찾은 횟수 = 연결 시도 횟수다. */
    private static final class CountingDnsResolver implements DnsResolver {
        private final AtomicInteger count = new AtomicInteger();

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            count.incrementAndGet();
            return SystemDefaultDnsResolver.INSTANCE.resolve(host);
        }

        @Override
        public String resolveCanonicalHostname(String host) throws UnknownHostException {
            return SystemDefaultDnsResolver.INSTANCE.resolveCanonicalHostname(host);
        }
    }
}
