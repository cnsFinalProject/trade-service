package com.br.trade.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.common.client.FeignCommonConfig;
import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.dto.contract.ContractPartyResponse;
import com.sun.net.httpserver.HttpServer;
import feign.RetryableException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.FeignAutoConfiguration;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** UserClientTest와 같은 방법으로 가짜 contract 서버를 띄운다. 시간 제한은 application.yaml 값 그대로다. */
@SpringBootTest(classes = FeignCommonConfig.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "SERVICE_TOKEN=test-service-token")
@ImportAutoConfiguration({FeignAutoConfiguration.class, JacksonAutoConfiguration.class,
        HttpMessageConvertersAutoConfiguration.class})
class ContractClientTest {

    private static final HttpServer server = startServer();
    private static final AtomicInteger calls = new AtomicInteger();
    private static volatile int status;
    private static volatile String body;
    private static volatile long delayMillis;
    private static volatile String uri;
    private static volatile String token;

    @Autowired
    ContractClient contractClient;

    @DynamicPropertySource
    static void contractBaseUrl(DynamicPropertyRegistry registry) {
        registry.add("br.contract.base-url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @BeforeEach
    void setUp() {
        calls.set(0);
        status = 200;
        body = "{\"isParty\":true,\"role\":\"LENDER\",\"status\":\"REPAYING\",\"disbursed\":true}";
        delayMillis = 0;
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    @Test
    void 서비스_토큰을_실어_부르고_당사자인지와_송금이_끝났는지를_받는다() {
        assertThat(contractClient.getParty(10L, 7L)).isEqualTo(new ContractPartyResponse(true, true));
        assertThat(uri).isEqualTo("/internal/contracts/10/parties?userId=7");
        assertThat(token).isEqualTo("test-service-token");
    }

    @Test
    void 당사자가_아니면_role과_status가_null이어도_읽는다() {
        body = "{\"isParty\":false,\"role\":null,\"status\":null,\"disbursed\":false}";

        assertThat(contractClient.getParty(10L, 7L)).isEqualTo(new ContractPartyResponse(false, false));
    }

    @Test
    void 없는_계약이면_404_CONTRACT_NOT_FOUND를_그대로_던진다() {
        status = 404;
        body = """
                {"code":"CONTRACT_NOT_FOUND","message":"약속을 찾을 수 없어요.","fieldErrors":[],"details":{},"traceId":"t"}
                """;

        assertThatThrownBy(() -> contractClient.getParty(99L, 7L))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode().name()).isEqualTo("CONTRACT_NOT_FOUND");
                    assertThat(e.getErrorCode().status()).isEqualTo(HttpStatus.NOT_FOUND);
                });
    }

    @Test
    void 상대가_5xx면_UPSTREAM_UNAVAILABLE이고_다시_부르지_않는다() {
        status = 500;

        assertThatThrownBy(() -> contractClient.getParty(10L, 7L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));
        assertThat(calls).hasValue(1);
    }

    @Test
    @Timeout(10)
    void 응답이_2초를_넘으면_끊고_다시_부르지_않는다() {
        delayMillis = 3_000;

        // GlobalExceptionHandler가 503 UPSTREAM_UNAVAILABLE로 바꾸는 예외
        assertThatThrownBy(() -> contractClient.getParty(10L, 7L)).isInstanceOf(RetryableException.class);
        assertThat(calls).hasValue(1);
    }

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                calls.incrementAndGet();
                uri = exchange.getRequestURI().toString();
                token = exchange.getRequestHeaders().getFirst("X-Service-Token");
                sleep(delayMillis);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
