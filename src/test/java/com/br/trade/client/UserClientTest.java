package com.br.trade.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.common.client.FeignCommonConfig;
import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.dto.user.PinApprovalConsumeRequest;
import com.br.trade.dto.user.PinApprovalConsumeRequest.Purpose;
import com.br.trade.dto.user.PinApprovalConsumeResponse;
import com.br.trade.dto.user.TransferAccountResponse;
import com.br.trade.dto.user.UserSummaryResponse;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

// Feign은 MockRestServiceServer로 가로챌 수 없어 실제 HTTP를 받는 가짜 user 서버를 띄운다. 시간 제한은 application.yaml 값 그대로다
@SpringBootTest(classes = FeignCommonConfig.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "SERVICE_TOKEN=test-service-token")
@ImportAutoConfiguration({FeignAutoConfiguration.class, JacksonAutoConfiguration.class,
        HttpMessageConvertersAutoConfiguration.class})
class UserClientTest {

    private static final HttpServer server = startServer();
    private static final AtomicInteger calls = new AtomicInteger();
    private static volatile int status;
    private static volatile long delayMillis;
    private static volatile String path;
    private static volatile String token;
    private static volatile String requestBody;

    @Autowired
    UserClient userClient;

    @DynamicPropertySource
    static void userBaseUrl(DynamicPropertyRegistry registry) {
        registry.add("br.user.base-url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @BeforeEach
    void setUp() {
        calls.set(0);
        status = 200;
        delayMillis = 0;
    }

    @AfterAll
    static void stopServer() {
        server.stop(0);
    }

    @Test
    void 서비스_토큰을_실어_부르고_이름과_상태를_받는다() {
        UserSummaryResponse response = userClient.getSummary(7L);

        assertThat(response).isEqualTo(new UserSummaryResponse("가짜이름", "PENDING"));
        assertThat(path).isEqualTo("/internal/users/7/summary");
        assertThat(token).isEqualTo("test-service-token");
    }

    @Test
    void 송금용_주계좌를_받고_toString에는_이름과_핀테크이용번호가_없다() {
        TransferAccountResponse response = userClient.getTransferAccount(7L);

        assertThat(response).isEqualTo(new TransferAccountResponse("FAKE-FINTECH-NUM-1", "901", "가짜이름"));
        assertThat(response.toString()).doesNotContain("FAKE-FINTECH-NUM-1", "가짜이름");
        assertThat(path).isEqualTo("/internal/users/7/transfer-account");
        assertThat(token).isEqualTo("test-service-token");
    }

    @Test
    void PIN_승인_토큰을_본문에_실어_쓰고_toString에는_토큰이_없다() {
        PinApprovalConsumeRequest request =
                new PinApprovalConsumeRequest("fake-approval-token", 7L, Purpose.REPAY, 31L, "fake-operation-id");

        assertThat(userClient.consumePinApproval(request))
                .isEqualTo(new PinApprovalConsumeResponse(false, "ALREADY_USED"));

        assertThat(path).isEqualTo("/internal/approvals/consume");
        assertThat(token).isEqualTo("test-service-token");
        assertThat(requestBody).isEqualTo("""
                {"approvalToken":"fake-approval-token","userId":7,"purpose":"REPAY","targetId":31,"operationId":"fake-operation-id"}""");
        assertThat(request.toString()).doesNotContain("fake-approval-token");
    }

    @Test
    void 상대가_5xx면_UPSTREAM_UNAVAILABLE이고_다시_부르지_않는다() {
        status = 500;

        assertThatThrownBy(() -> userClient.getSummary(7L))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE));
        assertThat(calls).hasValue(1);
    }

    @Test
    @Timeout(10)
    void 응답이_2초를_넘으면_끊고_다시_부르지_않는다() {
        delayMillis = 3_000;

        // GlobalExceptionHandler가 503 UPSTREAM_UNAVAILABLE로 바꾸는 예외
        assertThatThrownBy(() -> userClient.getSummary(7L)).isInstanceOf(RetryableException.class);
        assertThat(calls).hasValue(1);
    }

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                calls.incrementAndGet();
                path = exchange.getRequestURI().getPath();
                token = exchange.getRequestHeaders().getFirst("X-Service-Token");
                requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                sleep(delayMillis);
                byte[] body = (path.endsWith("/transfer-account")
                        ? "{\"fintechUseNum\":\"FAKE-FINTECH-NUM-1\",\"bankCode\":\"901\",\"holderName\":\"가짜이름\"}"
                        : path.endsWith("/consume") ? "{\"valid\":false,\"reason\":\"ALREADY_USED\"}"
                        : "{\"name\":\"가짜이름\",\"status\":\"PENDING\",\"pinSet\":false}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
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
