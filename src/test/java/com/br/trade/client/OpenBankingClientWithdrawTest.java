package com.br.trade.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.trade.config.OpenBankingConfig;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.openbanking.TransferOutcome;
import com.br.trade.dto.transfer.TransferFault;
import com.br.trade.entity.TransferStepType;
import com.br.trade.service.ResultClassifier;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** INT-OB-01 출금이체. 실제 연결 설정(OpenBankingConfig)으로 실제 HTTP를 받는 가짜 서버를 부른다. */
@ExtendWith(OutputCaptureExtension.class)
class OpenBankingClientWithdrawTest {

    private static final String API_KEY = "fake-test-key-0000";
    private static final String BANK_TRAN_ID = "M202612345U000000001";
    private static final String FINTECH_USE_NUM = "FAKEFINTECHUSENUM0000001";
    private static final String CONTRACT_ACCOUNT_NUM = "9990001112";
    private static final Instant REQUESTED_AT = Instant.parse("2026-01-01T03:00:00Z");
    private static final long SENDER_ID = 7700001L;
    private static final String SENDER_NAME = "가짜보냄";
    private static final String RECEIVER_NAME = "가짜받음";
    private static final String OK = """
            {"api_tran_dtm":"20260101120000000","rsp_code":"A0000","rsp_message":"","bank_tran_id":"M202612345U000000001",
             "bank_tran_date":"20260101","bank_rsp_code":"000","bank_rsp_message":"","tran_amt":"300000","wd_limit_remain_amt":"9700000"}
            """;

    private record Received(String method, String path, String apiKey, List<String> mockFault, String body) {
    }

    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final ResultClassifier classifier = new ResultClassifier();
    private volatile HttpHandler handler;
    private HttpServer server;
    private AnnotationConfigApplicationContext context;
    private OpenBankingClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            received.add(new Received(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                    exchange.getRequestHeaders().getFirst("X-API-Key"),
                    exchange.getRequestHeaders().get("X-Mock-Fault"), body));
            handler.handle(exchange);
        });
        server.start();
        answer(200, OK);

        context = new AnnotationConfigApplicationContext();
        TestPropertyValues.of(
                "br.openbanking.base-url=http://127.0.0.1:" + server.getAddress().getPort(),
                "br.openbanking.api-key=" + API_KEY,
                "br.openbanking.contract-account-num=" + CONTRACT_ACCOUNT_NUM).applyTo(context);
        context.registerBean(RestClient.Builder.class, () -> RestClient.builder());
        context.register(OpenBankingConfig.class);
        context.refresh();
        client = context.getBean(OpenBankingClient.class);
    }

    @AfterEach
    void 개인정보와_키는_어떤_경우에도_로그에_남지_않는다(CapturedOutput output) {
        context.close();
        server.stop(0);
        assertThat(output.getAll()).doesNotContain(SENDER_NAME, RECEIVER_NAME, FINTECH_USE_NUM, CONTRACT_ACCOUNT_NUM,
                String.valueOf(SENDER_ID), "바로바로", API_KEY, "rsp_message");
    }

    @Test
    void 명세_칸을_모두_문자열로_채워_키와_함께_보내고_답을_돌려준다(CapturedOutput output) {
        assertThat(withdraw(RECEIVER_NAME))
                .isEqualTo(new TransferAnswer(TransferDelivery.RECEIVED, "A0000", "000", "20260101120000000"));

        assertThat(received).hasSize(1);
        Received request = received.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v2.0/transfer/withdraw/fin_num");
        assertThat(request.apiKey()).isEqualTo(API_KEY);
        JsonNode body = JsonMapper.shared().readTree(request.body());
        assertThat(body).isEqualTo(JsonMapper.shared().readTree("""
                {"bank_tran_id":"%s","cntr_account_type":"N","cntr_account_num":"%s","dps_print_content":"T42",
                 "fintech_use_num":"%s","wd_print_content":"바로바로 %s","tran_amt":"300000","tran_dtime":"20260101120000",
                 "req_client_name":"%s","req_client_num":"%d","transfer_purpose":"TR"}
                """.formatted(BANK_TRAN_ID, CONTRACT_ACCOUNT_NUM, FINTECH_USE_NUM, RECEIVER_NAME,
                SENDER_NAME, SENDER_ID)));
        assertThat(output).contains("bank_tran_id=" + BANK_TRAN_ID + " RECEIVED rsp_code=A0000 bank_rsp_code=000");
    }

    @ParameterizedTest
    @EnumSource
    void 장애를_주면_출금에_그_이름을_헤더로_싣는다(TransferFault fault) {
        withdraw(RECEIVER_NAME, fault);

        assertThat(received).hasSize(1);
        assertThat(received.getFirst().mockFault()).containsExactly(fault.name());
    }

    @Test
    void 장애가_없으면_헤더도_없다() {
        withdraw(RECEIVER_NAME);

        assertThat(received).hasSize(1);
        assertThat(received.getFirst().mockFault()).isNull();
    }

    @ParameterizedTest
    @CsvSource({
            "2026-01-01T14:59:59.999Z, 20260101235959",
            "2026-01-01T15:00:00.000Z, 20260102000000"}) // UTC로는 아직 1월 1일
    void 요청_시각은_넘겨받은_값을_한국_날짜와_시각으로_바꿔_보낸다(Instant requestedAt, String expected) {
        client.withdraw(BANK_TRAN_ID, requestedAt, 42L, FINTECH_USE_NUM, 300_000L, SENDER_ID, SENDER_NAME, RECEIVER_NAME, null);

        assertThat(JsonMapper.shared().readTree(received.getFirst().body()).get("tran_dtime").stringValue())
                .isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "가, 바로바로 가",
            "가나다라마바사아, 바로바로 가나다라마바사아",
            "가나다라마바사아자, 바로바로 가나다라마바사아자", // 딱 14자
            "가나다라마바사아자차, 바로바로 가나다라마바사아자"})
    void 적요는_14자까지이고_넘치면_이름_뒤쪽을_자른다(String receiverName, String expected) {
        withdraw(receiverName);

        assertThat(JsonMapper.shared().readTree(received.getFirst().body()).get("wd_print_content").stringValue())
                .isEqualTo(expected)
                .hasSizeLessThanOrEqualTo(14);
    }

    @Test
    void 거절_응답은_예외가_아니라_받은_코드로_돌려준다() {
        answer(200, "{\"rsp_code\":\"A0002\",\"bank_tran_id\":\"" + BANK_TRAN_ID + "\",\"bank_rsp_code\":\"422\"}");

        TransferAnswer answer = withdraw(RECEIVER_NAME);

        assertThat(answer).isEqualTo(new TransferAnswer(TransferDelivery.RECEIVED, "A0002", "422", null));
        assertThat(classifier.classify(TransferStepType.WITHDRAW, answer).outcome()).isEqualTo(TransferOutcome.REJECTED);
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '`', value = {
            "A0000, 000, `,\"bank_tran_id\":\"M202612345U000000002\"`",
            "A0000, 000, ``",
            "A0000, 000, `,\"bank_tran_id\":null`",
            "A0002, 422, `,\"bank_tran_id\":\"M202612345U000000002\"`",
            "A0002, 422, ``",
            "A0002, 422, `,\"bank_tran_id\":null`",
            "A0002, 113, `,\"bank_tran_id\":\"M202612345U000000002\"`",
            "A0002, 113, ``",
            "A0002, 113, `,\"bank_tran_id\":null`"})
    void 응답의_거래번호가_보낸_번호와_다르거나_없으면_성공_거절_점검_모두_모름이다(
            String rspCode, String bankRspCode, String bankTranId, CapturedOutput output) {
        answer(200, "{\"rsp_code\":\"" + rspCode + "\",\"bank_rsp_code\":\"" + bankRspCode + "\"" + bankTranId + "}");

        assertUnknown(withdraw(RECEIVER_NAME), TransferDelivery.NO_RESPONSE);
        assertThat(received).hasSize(1);
        assertThat(output).containsPattern("WARN.*보낸 1건과 맞지 않음 bank_tran_id=" + BANK_TRAN_ID);
    }

    @Test
    void 연결_20개가_꽉_차면_안_들어옴이고_서버에_요청이_가지_않는다(CapturedOutput output) throws Exception {
        CountDownLatch arrived = new CountDownLatch(20);
        CountDownLatch release = new CountDownLatch(1);
        handler = exchange -> {
            arrived.countDown();
            await(release);
            respond(exchange, 200, OK);
        };
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var busy = IntStream.range(0, 20)
                    .mapToObj(i -> executor.submit(() -> withdraw(RECEIVER_NAME))).toList();
            assertThat(arrived.await(1500, TimeUnit.MILLISECONDS)).isTrue();

            TransferAnswer answer = withdraw(RECEIVER_NAME);
            release.countDown();

            assertThat(answer).isEqualTo(TransferAnswer.without(TransferDelivery.NOT_SENT));
            assertThat(classifier.classify(TransferStepType.WITHDRAW, answer).outcome()).isEqualTo(TransferOutcome.NOT_RECEIVED);
            assertThat(received).hasSize(20);
            for (var each : busy) {
                assertThat(each.get().delivery()).isEqualTo(TransferDelivery.RECEIVED);
            }
        }
        assertThat(output).contains("ConnectionRequestTimeoutException");
    }

    @Test
    void 응답이_2초를_넘으면_안_나감이_아니라_모름이다() {
        CountDownLatch release = new CountDownLatch(1);
        handler = exchange -> {
            await(release);
            respond(exchange, 200, OK);
        };

        assertUnknownWithinTotalTimeout();
        release.countDown();
    }

    @Test
    void 본문을_조금씩_보내_합계가_2초를_넘으면_요청을_끊고_모름이다() throws Exception {
        CountDownLatch disconnected = new CountDownLatch(1);
        handler = exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 0);
            try {
                // 한 번 쉬는 시간은 짧아 읽기 제한에는 걸리지 않는다
                for (int i = 0; i < 100; i++) {
                    exchange.getResponseBody().write(' ');
                    exchange.getResponseBody().flush();
                    Thread.sleep(100);
                }
            } catch (IOException e) {
                disconnected.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };

        assertUnknownWithinTotalTimeout();
        assertThat(disconnected.await(3, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void 연결이_거절되면_안_나감이_아니라_모름이다() {
        server.stop(0);

        assertUnknown(withdraw(RECEIVER_NAME), TransferDelivery.NO_RESPONSE);
        assertThat(received).isEmpty();
    }

    @Test
    void 요청을_받고_답_없이_끊으면_모름이고_다시_보내지_않는다() {
        handler = HttpExchange::close;

        assertUnknown(withdraw(RECEIVER_NAME), TransferDelivery.NO_RESPONSE);
        assertThat(received).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 301, 302, 307, 308, 500, 503})
    void 상태가_200이_아니면_본문이_성공이어도_모름이고_한_번만_보낸다(int status) {
        handler = exchange -> {
            exchange.getResponseHeaders().add("Location", "/moved");
            respond(exchange, status, OK);
        };

        assertUnknown(withdraw(RECEIVER_NAME), TransferDelivery.NO_RESPONSE);
        assertThat(received).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{깨진 본문", "", "null", "[]"})
    void 본문이_깨졌거나_비었으면_모름이고_한_번만_보낸다(String body) {
        answer(200, body);

        assertUnknown(withdraw(RECEIVER_NAME), TransferDelivery.NO_RESPONSE);
        assertThat(received).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 404, 499})
    void 오픈뱅킹이_4xx면_모름이고_ERROR_로그를_남긴다(int status, CapturedOutput output) {
        answer(status, OK);

        assertUnknown(withdraw(RECEIVER_NAME), TransferDelivery.CLIENT_ERROR);
        assertThat(received).hasSize(1);
        assertThat(output).containsPattern("ERROR.*오픈뱅킹 이체 호출 오류 bank_tran_id=" + BANK_TRAN_ID);
    }

    private TransferAnswer withdraw(String receiverName) {
        return withdraw(receiverName, null);
    }

    private TransferAnswer withdraw(String receiverName, TransferFault fault) {
        return client.withdraw(BANK_TRAN_ID, REQUESTED_AT, 42L, FINTECH_USE_NUM, 300_000L, SENDER_ID, SENDER_NAME, receiverName,
                fault);
    }

    private void assertUnknownWithinTotalTimeout() {
        long startedAt = System.nanoTime();
        assertUnknown(withdraw(RECEIVER_NAME), TransferDelivery.NO_RESPONSE);
        assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
                .isBetween(Duration.ofMillis(1900), Duration.ofMillis(3000));
        assertThat(received).hasSize(1);
    }

    private void assertUnknown(TransferAnswer answer, TransferDelivery expected) {
        assertThat(answer).isEqualTo(TransferAnswer.without(expected));
        assertThat(classifier.classify(TransferStepType.WITHDRAW, answer).outcome()).isEqualTo(TransferOutcome.UNKNOWN);
    }

    private void answer(int status, String body) {
        handler = exchange -> respond(exchange, status, body);
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
