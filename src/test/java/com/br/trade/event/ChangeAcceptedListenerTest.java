package com.br.trade.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=true", "SERVICE_TOKEN=test-service-token"})
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class ChangeAcceptedListenerTest {

    private static final AtomicLong CONTRACT_IDS = new AtomicLong(7000);

    @Container
    @ServiceConnection
    static final MariaDBContainer MARIADB = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Container
    @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.1"));

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    private ConsumerFactory<String, String> consumerFactory;
    @Autowired
    private JdbcClient jdbcClient;
    @MockitoSpyBean
    private RecordInterceptor<Object, Object> recordInterceptor;

    private long contractId;

    @BeforeEach
    void setUp() {
        contractId = CONTRACT_IDS.incrementAndGet();
        jdbcClient.sql("""
                INSERT INTO tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd, prn_clm_amt,
                                            int_clm_amt, pay_prn_amt, stts_cd)
                VALUES (?, 1, 'L-OLD', 1, '1', '2099-01-31', 1000, 0, 0, 'SCHEDULED')
                """).param(contractId).update();
    }

    @Test
    void 이벤트를_받으면_변경_일정을_적용한다() {
        send(UUID.randomUUID().toString(), body());

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(rows())
                .containsExactly("1 SUPERSEDED L-OLD", "1-1 SCHEDULED L-NEW", "1-2 SCHEDULED L-NEW"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "\"contractId\": | \"x\":",
            "\"changeId\":31 | \"changeId\":null",
            "\"version\":2 | \"version\":null",
            "\"contractNo\":\"L-NEW\" | \"contractNo\":\" \"",
            "\"version\":2 | \"version\":\"가짜비밀\"",
            "\"version\":2 | \"version\"가짜비밀"})
    void 본문을_읽을_수_없거나_필수_칸이_비면_한_번만_읽고_DLT로_보낸다(String from, String to, CapturedOutput output) {
        String eventId = UUID.randomUUID().toString();
        String body = body().replace(from, to);
        assertThat(body).isNotEqualTo(body());

        send(eventId, body);

        ConsumerRecord<String, String> dead = awaitDeadLetter(eventId);
        assertThat(dead.value()).isEqualTo(body);
        verify(recordInterceptor, times(1)).intercept(
                argThat(record -> record != null && eventId.equals(header(record, "eventId"))), any());
        dead.headers().forEach(header -> {
            if (header.key().startsWith("kafka_dlt-exception")) {
                assertThat(new String(header.value(), StandardCharsets.UTF_8)).doesNotContain("가짜비밀", "2099-02-01");
            }
        });
        assertThat(output.getAll()).doesNotContain("가짜비밀", "2099-02-01");
        assertThat(rows()).containsExactly("1 SCHEDULED L-OLD");
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM tb_prcs_evt_l WHERE evt_id = ?").param(eventId)
                .query(Long.class).single()).isZero();
    }

    private String body() {
        return """
                {"contractId":%d,"changeId":31,"version":2,"contractNo":"L-NEW","newSchedule":[\
                {"label":"1-1","dueDate":"2099-02-01","amount":400},{"label":"1-2","dueDate":"2099-03-01","amount":600}]}"""
                .formatted(contractId);
    }

    private List<String> rows() {
        return jdbcClient.sql("""
                SELECT CONCAT(inst_indct_nm, ' ', stts_cd, ' ', doc_no) FROM tb_rpmt_inst_d
                WHERE ctrt_sn = ? ORDER BY ctrt_ver_no, inst_no
                """).param(contractId).query(String.class).list();
    }

    private void send(String eventId, String body) {
        ProducerRecord<String, String> record = new ProducerRecord<>("change-accepted", String.valueOf(contractId), body);
        record.headers().add("eventId", eventId.getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(record).join();
    }

    private ConsumerRecord<String, String> awaitDeadLetter(String eventId) {
        try (Consumer<String, String> consumer = consumerFactory.createConsumer("dlt-" + eventId, null)) {
            consumer.subscribe(List.of("change-accepted.DLT"));
            long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (System.nanoTime() < end) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                    if (eventId.equals(header(record, "eventId"))) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("DLT에 오지 않음");
    }

    private static String header(ConsumerRecord<?, ?> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }
}
