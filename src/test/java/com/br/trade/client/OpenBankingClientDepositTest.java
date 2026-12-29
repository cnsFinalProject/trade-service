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
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** INT-OB-02 입금이체(입금 · 반환). 실제 연결 설정(OpenBankingConfig)으로 실제 HTTP를 받는 가짜 서버를 부른다. */
@ExtendWith(OutputCaptureExtension.class)
class OpenBankingClientDepositTest {

    private static final String API_KEY = "fake-test-key-0000";
    private static final String BANK_TRAN_ID = "M202612345U000000001";
    private static final String FINTECH_USE_NUM = "FAKEFINTECHUSENUM0000001";
    private static final String CONTRACT_ACCOUNT_NUM = "9990001112";
    private static final Instant REQUESTED_AT = Instant.parse("2026-01-01T03:00:00Z");
    private static final long SENDER_ID = 7700001L;
    private static final String SENDER_NAME = "가짜보냄";
    private static final String ITEM = """
            {"tran_no":"1","bank_tran_id":"M202612345U000000001","bank_tran_date":"20260101","bank_rsp_code":"000",
             "bank_rsp_message":"","tran_amt":"300000"}""";
    private static final String OK = withResList("[" + ITEM + "]");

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
        assertThat(output.getAll()).doesNotContain(SENDER_NAME, FINTECH_USE_NUM, CONTRACT_ACCOUNT_NUM,
                String.valueOf(SENDER_ID), "바로바로", API_KEY, "rsp_message");
    }

    @ParameterizedTest
    @CsvSource({"DEPOSIT, 바로바로 가짜보냄", "RETURN, 바로바로 반환"})
    void 입금과_반환은_적요만_다르고_명세_칸을_모두_문자열로_채워_보낸다(
            TransferStepType stepType, String printContent, CapturedOutput output) {
        assertThat(send(stepType))
                .isEqualTo(new TransferAnswer(TransferDelivery.RECEIVED, "A0000", "000", "20260101120000000"));

        assertThat(received).hasSize(1);
        Received request = received.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v2.0/transfer/deposit/fin_num");
        assertThat(request.apiKey()).isEqualTo(API_KEY);
        assertThat(JsonMapper.shared().readTree(request.body())).isEqualTo(JsonMapper.shared().readTree("""
                {"cntr_account_type":"N","cntr_account_num":"%s","wd_print_content":"T42","name_check_option":"off",
                 "tran_dtime":"20260101120000","req_cnt":"1",
                 "req_list":[{"tran_no":"1","bank_tran_id":"%s","fintech_use_num":"%s","print_content":"%s",
                              "tran_amt":"300000","req_client_name":"%s","req_client_num":"%d","transfer_purpose":"TR"}]}
                """.formatted(CONTRACT_ACCOUNT_NUM, BANK_TRAN_ID, FINTECH_USE_NUM, printContent, SENDER_NAME, SENDER_ID)));
        assertThat(output).contains("INT-OB-02 bank_tran_id=" + BANK_TRAN_ID + " RECEIVED rsp_code=A0000 bank_rsp_code=000");
    }

    @ParameterizedTest
    @EnumSource
    void 장애를_주면_입금과_반환에_그_이름을_헤더로_싣는다(TransferFault fault) {
        send(TransferStepType.DEPOSIT, fault);
        send(TransferStepType.RETURN, fault);

        assertThat(received).extracting(Received::mockFault)
                .containsExactly(List.of(fault.name()), List.of(fault.name()));
    }

    @ParameterizedTest
    @EnumSource(names = {"DEPOSIT", "RETURN"})
    void 장애가_없으면_헤더도_없다(TransferStepType stepType) {
        send(stepType);

        assertThat(received).hasSize(1);
        assertThat(received.getFirst().mockFault()).isNull();
    }

    @ParameterizedTest
    @CsvSource({
            "가나다라마바사아자차카타파하거, 바로바로 가나다라마바사아자차카타파하거", // 15자, 딱 20자
            "가나다라마바사아자차카타파하거너, 바로바로 가나다라마바사아자차카타파하거"})
    void 입금_적요는_20자까지이고_넘치면_이름_뒤쪽을_자른다(String senderName, String expected) {
        client.deposit(BANK_TRAN_ID, REQUESTED_AT, 42L, FINTECH_USE_NUM, 300_000L, SENDER_ID, senderName, null);

        JsonNode item = sentBody().get("req_list").get(0);
        assertThat(item.get("print_content").stringValue()).isEqualTo(expected).hasSize(20);
        assertThat(item.get("req_client_name").stringValue()).isEqualTo(senderName);
    }

    @ParameterizedTest
    @CsvSource({
            "2026-01-01T14:59:59.999Z, 20260101235959",
            "2026-01-01T15:00:00.000Z, 20260102000000"}) // UTC로는 아직 1월 1일
    void 요청_시각은_넘겨받은_값을_한국_날짜와_시각으로_바꿔_보낸다(Instant requestedAt, String expected) {
        client.deposit(BANK_TRAN_ID, requestedAt, 42L, FINTECH_USE_NUM, 300_000L, SENDER_ID, SENDER_NAME, null);

        assertThat(sentBody().get("tran_dtime").stringValue()).isEqualTo(expected);
    }

    @ParameterizedTest
    @EnumSource(names = {"DEPOSIT", "RETURN"})
    void 등록_계좌_없음은_받은_코드로_돌려주고_거절로_나눈다(TransferStepType stepType) {
        answer(200, OK.replace("A0000", "A0304").replace("\"bank_rsp_code\":\"000\"", "\"bank_rsp_code\":\"\""));

        TransferAnswer answer = send(stepType);

        assertThat(answer).isEqualTo(new TransferAnswer(TransferDelivery.RECEIVED, "A0304", "", "20260101120000000"));
        assertThat(classifier.classify(stepType, answer).outcome()).isEqualTo(TransferOutcome.REJECTED);
    }

    static List<String> 보낸_1건과_맞지_않는_응답() {
        return List.of(
                "{\"api_tran_dtm\":\"20260101120000000\",\"rsp_code\":\"A0000\"}",
                withResList("null"),
                withResList("[]"),
                withResList("[" + ITEM + "," + ITEM + "]"),
                withResList("[null]"),
                withResList("[" + ITEM.replace("U000000001", "U000000002") + "]"),
                withResList("[{\"bank_rsp_code\":\"000\"}]"));
    }

    @ParameterizedTest
    @MethodSource("보낸_1건과_맞지_않는_응답")
    void 응답이_보낸_1건과_맞지_않으면_성공_코드여도_모름이고_한_번만_보낸다(String body) {
        answer(200, body);

        assertUnknown(send(TransferStepType.DEPOSIT), TransferDelivery.NO_RESPONSE);
        assertThat(received).hasSize(1);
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
                    .mapToObj(i -> executor.submit(() -> send(TransferStepType.DEPOSIT))).toList();
            assertThat(arrived.await(1500, TimeUnit.MILLISECONDS)).isTrue();

            TransferAnswer answer = send(TransferStepType.DEPOSIT);
            release.countDown();

            assertThat(answer).isEqualTo(TransferAnswer.without(TransferDelivery.NOT_SENT));
            assertThat(classifier.classify(TransferStepType.DEPOSIT, answer).outcome()).isEqualTo(TransferOutcome.NOT_RECEIVED);
            assertThat(received).hasSize(20);
            for (var each : busy) {
                assertThat(each.get().delivery()).isEqualTo(TransferDelivery.RECEIVED);
            }
        }
        assertThat(output).contains("ConnectionRequestTimeoutException");
    }

    @Test
    void 응답이_2초를_넘으면_안_나감이_아니라_모름이고_한_번만_보낸다() {
        CountDownLatch release = new CountDownLatch(1);
        handler = exchange -> {
            await(release);
            respond(exchange, 200, OK);
        };

        long startedAt = System.nanoTime();
        assertUnknown(send(TransferStepType.DEPOSIT), TransferDelivery.NO_RESPONSE);
        assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
                .isBetween(Duration.ofMillis(1900), Duration.ofMillis(3000));
        assertThat(received).hasSize(1);
        release.countDown();
    }

    @Test
    void 연결이_거절되면_안_나감이_아니라_모름이다() {
        server.stop(0);

        assertUnknown(send(TransferStepType.DEPOSIT), TransferDelivery.NO_RESPONSE);
        assertThat(received).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 302, 307, 500, 503})
    void 상태가_200이_아니면_본문이_성공이어도_모름이고_한_번만_보낸다(int status) {
        handler = exchange -> {
            exchange.getResponseHeaders().add("Location", "/moved");
            respond(exchange, status, OK);
        };

        assertUnknown(send(TransferStepType.DEPOSIT), TransferDelivery.NO_RESPONSE);
        assertThat(received).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{깨진 본문", "", "null", "[]"})
    void 본문이_깨졌거나_비었으면_모름이고_한_번만_보낸다(String body) {
        answer(200, body);

        assertUnknown(send(TransferStepType.DEPOSIT), TransferDelivery.NO_RESPONSE);
        assertThat(received).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 404})
    void 오픈뱅킹이_4xx면_모름이고_ERROR_로그를_남긴다(int status, CapturedOutput output) {
        answer(status, OK);

        assertUnknown(send(TransferStepType.DEPOSIT), TransferDelivery.CLIENT_ERROR);
        assertThat(received).hasSize(1);
        assertThat(output).containsPattern("ERROR.*오픈뱅킹 이체 호출 오류 bank_tran_id=" + BANK_TRAN_ID);
    }

    private TransferAnswer send(TransferStepType stepType) {
        return send(stepType, null);
    }

    private TransferAnswer send(TransferStepType stepType, TransferFault fault) {
        return stepType == TransferStepType.RETURN
                ? client.returnToSender(BANK_TRAN_ID, REQUESTED_AT, 42L, FINTECH_USE_NUM, 300_000L, SENDER_ID, SENDER_NAME, fault)
                : client.deposit(BANK_TRAN_ID, REQUESTED_AT, 42L, FINTECH_USE_NUM, 300_000L, SENDER_ID, SENDER_NAME, fault);
    }

    private JsonNode sentBody() {
        return JsonMapper.shared().readTree(received.getFirst().body());
    }

    private void assertUnknown(TransferAnswer answer, TransferDelivery expected) {
        assertThat(answer).isEqualTo(TransferAnswer.without(expected));
        assertThat(classifier.classify(TransferStepType.DEPOSIT, answer).outcome()).isEqualTo(TransferOutcome.UNKNOWN);
    }

    private static String withResList(String resList) {
        return "{\"api_tran_dtm\":\"20260101120000000\",\"rsp_code\":\"A0000\",\"rsp_message\":\"\",\"res_cnt\":\"1\",\"res_list\":"
                + resList + "}";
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
