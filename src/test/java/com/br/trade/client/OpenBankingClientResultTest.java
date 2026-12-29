package com.br.trade.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.trade.config.OpenBankingConfig;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.openbanking.TransferOutcome;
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
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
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
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** INT-OB-03 이체결과조회. 실제 연결 설정(OpenBankingConfig)으로 실제 HTTP를 받는 가짜 서버를 부른다. */
@ExtendWith(OutputCaptureExtension.class)
class OpenBankingClientResultTest {

    private static final String API_KEY = "fake-test-key-0000";
    private static final String BANK_TRAN_ID = "M202612345U000000001";
    private static final String CONTRACT_ACCOUNT_NUM = "9990001112";
    private static final Instant REQUESTED_AT = Instant.parse("2026-01-01T03:00:00Z");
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
    void 약정계좌와_키는_어떤_경우에도_로그에_남지_않는다(CapturedOutput output) {
        context.close();
        server.stop(0);
        assertThat(output.getAll()).doesNotContain(CONTRACT_ACCOUNT_NUM, API_KEY, "rsp_message");
    }

    @ParameterizedTest
    @CsvSource({"WITHDRAW, 1", "DEPOSIT, 2", "RETURN, 2"})
    void 종류별로_명세_칸을_모두_문자열로_채워_키와_함께_보내고_답을_돌려준다(
            TransferStepType stepType, String checkType, CapturedOutput output) {
        LocalDateTime before = nowInKorea();
        TransferAnswer answer = client.inquireResult(stepType, BANK_TRAN_ID, REQUESTED_AT, 300_000L);
        LocalDateTime after = nowInKorea();

        assertThat(answer).isEqualTo(new TransferAnswer(TransferDelivery.RECEIVED, "A0000", "000", "20260101120000000"));
        assertThat(received).hasSize(1);
        Received request = received.getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v2.0/transfer/result");
        assertThat(request.apiKey()).isEqualTo(API_KEY);
        assertThat(request.mockFault()).isNull();
        ObjectNode body = (ObjectNode) JsonMapper.shared().readTree(request.body());
        String tranDtime = body.remove("tran_dtime").stringValue();
        assertThat(tranDtime).matches("\\d{14}");
        // 원거래의 요청 시각이 아니라 조회하는 지금이다
        assertThat(LocalDateTime.parse(tranDtime, DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))).isBetween(before, after);
        assertThat(body).isEqualTo(JsonMapper.shared().readTree("""
                {"check_type":"%s","req_cnt":"1",
                 "req_list":[{"tran_no":"1","org_bank_tran_id":"%s","org_bank_tran_date":"20260101","org_tran_amt":"300000"}]}
                """.formatted(checkType, BANK_TRAN_ID)));
        assertThat(output)
                .contains("오픈뱅킹 결과조회 INT-OB-03 bank_tran_id=" + BANK_TRAN_ID + " RECEIVED rsp_code=A0000 bank_rsp_code=000")
                .doesNotContain("오픈뱅킹 이체 ");
    }

    @ParameterizedTest
    @CsvSource({
            "2026-01-01T14:59:59.999Z, 20260101",
            "2026-01-01T15:00:00.000Z, 20260102"}) // UTC로는 아직 1월 1일
    void 원거래_날짜는_넘겨받은_요청_시각의_한국_날짜다(Instant requestedAt, String expected) {
        client.inquireResult(TransferStepType.WITHDRAW, BANK_TRAN_ID, requestedAt, 300_000L);

        assertThat(JsonMapper.shared().readTree(received.getFirst().body())
                .get("req_list").get(0).get("org_bank_tran_date").stringValue()).isEqualTo(expected);
    }

    @Test
    void 받은_적_없는_번호는_받은_코드로_돌려주고_안_들어옴으로_나눈다() {
        answer(200, OK.replace("A0000", "A0002").replace("\"bank_rsp_code\":\"000\"", "\"bank_rsp_code\":\"813\""));

        TransferAnswer answer = inquire();

        assertThat(answer).isEqualTo(new TransferAnswer(TransferDelivery.RECEIVED, "A0002", "813", "20260101120000000"));
        assertThat(classifier.classifyResult(TransferStepType.DEPOSIT, answer).outcome()).isEqualTo(TransferOutcome.NOT_RECEIVED);
    }

    static List<String> 물어본_1건과_맞지_않는_응답() {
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
    @MethodSource("물어본_1건과_맞지_않는_응답")
    void 응답이_물어본_1건과_맞지_않으면_성공_코드여도_모름이고_한_번만_보낸다(String body) {
        answer(200, body);

        assertUnknown(inquire(), TransferDelivery.NO_RESPONSE);
        assertThat(received).hasSize(1);
    }

    @Test
    void 연결_20개가_꽉_차_조회가_못_나가면_안_들어옴이_아니라_모름이다(CapturedOutput output) throws Exception {
        CountDownLatch arrived = new CountDownLatch(20);
        CountDownLatch release = new CountDownLatch(1);
        handler = exchange -> {
            arrived.countDown();
            await(release);
            respond(exchange, 200, OK);
        };
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var busy = IntStream.range(0, 20)
                    .mapToObj(i -> executor.submit(() -> inquire())).toList();
            assertThat(arrived.await(1500, TimeUnit.MILLISECONDS)).isTrue();

            TransferAnswer answer = inquire();
            release.countDown();

            assertUnknown(answer, TransferDelivery.NOT_SENT);
            assertThat(received).hasSize(20);
            for (var each : busy) {
                assertThat(each.get().delivery()).isEqualTo(TransferDelivery.RECEIVED);
            }
        }
        assertThat(output).contains("오픈뱅킹 결과조회 요청이 나가지 않음 bank_tran_id=" + BANK_TRAN_ID);
    }

    @Test
    void 응답이_2초를_넘으면_모름이고_한_번만_보낸다() {
        CountDownLatch release = new CountDownLatch(1);
        handler = exchange -> {
            await(release);
            respond(exchange, 200, OK);
        };

        long startedAt = System.nanoTime();
        assertUnknown(inquire(), TransferDelivery.NO_RESPONSE);
        assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
                .isBetween(Duration.ofMillis(1900), Duration.ofMillis(3000));
        assertThat(received).hasSize(1);
        release.countDown();
    }

    @Test
    void 연결이_거절되면_모름이다() {
        server.stop(0);

        assertUnknown(inquire(), TransferDelivery.NO_RESPONSE);
        assertThat(received).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 302, 307, 500, 503})
    void 상태가_200이_아니면_본문이_성공이어도_모름이고_한_번만_보낸다(int status) {
        handler = exchange -> {
            exchange.getResponseHeaders().add("Location", "/moved");
            respond(exchange, status, OK);
        };

        assertUnknown(inquire(), TransferDelivery.NO_RESPONSE);
        assertThat(received).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{깨진 본문", "", "null", "[]"})
    void 본문이_깨졌거나_비었으면_모름이고_한_번만_보낸다(String body) {
        answer(200, body);

        assertUnknown(inquire(), TransferDelivery.NO_RESPONSE);
        assertThat(received).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 404})
    void 오픈뱅킹이_4xx면_모름이고_ERROR_로그를_남긴다(int status, CapturedOutput output) {
        answer(status, OK);

        assertUnknown(inquire(), TransferDelivery.CLIENT_ERROR);
        assertThat(received).hasSize(1);
        assertThat(output).containsPattern("ERROR.*오픈뱅킹 결과조회 호출 오류 bank_tran_id=" + BANK_TRAN_ID);
    }

    private TransferAnswer inquire() {
        return client.inquireResult(TransferStepType.DEPOSIT, BANK_TRAN_ID, REQUESTED_AT, 300_000L);
    }

    /** 보내는 값이 초 단위라 초 아래를 버리고 비교한다. */
    private static LocalDateTime nowInKorea() {
        return LocalDateTime.now(ZoneId.of("Asia/Seoul")).truncatedTo(ChronoUnit.SECONDS);
    }

    private void assertUnknown(TransferAnswer answer, TransferDelivery expected) {
        assertThat(answer).isEqualTo(TransferAnswer.without(expected));
        assertThat(classifier.classifyResult(TransferStepType.DEPOSIT, answer).outcome()).isEqualTo(TransferOutcome.UNKNOWN);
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
