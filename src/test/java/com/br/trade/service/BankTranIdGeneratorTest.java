package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.trade.config.OpenBankingProperties;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class BankTranIdGeneratorTest {

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    JdbcClient jdbcClient;

    BankTranIdGenerator generator;

    @BeforeEach
    void setUp() {
        // 시퀀스는 DB 담당의 V5에서 만든다. 여기서는 테스트용으로 직접 만든다
        jdbcClient.sql("DROP SEQUENCE IF EXISTS sq_bank_dlng_id").update();
        jdbcClient.sql("CREATE SEQUENCE sq_bank_dlng_id START WITH 1 INCREMENT BY 1").update();
        generator = new BankTranIdGenerator(jdbcClient, new OpenBankingProperties(null, null, null, null));
    }

    @Test
    void 번호는_이용기관코드_U_9자리_일련번호로_20자다() {
        String id = generator.next();

        assertThat(id).hasSize(20).isEqualTo("M202612345U000000001");
    }

    @Test
    void 서버_기본_언어가_아랍어여도_일련번호는_0부터_9까지_숫자로_나온다() {
        Locale original = Locale.getDefault();
        Locale originalFormat = Locale.getDefault(Locale.Category.FORMAT);
        Locale originalDisplay = Locale.getDefault(Locale.Category.DISPLAY);
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"));

            assertThat(generator.next()).isEqualTo("M202612345U000000001");
        } finally {
            // setDefault(Locale)이 FORMAT · DISPLAY까지 덮으므로 종류별 값은 그 뒤에 되돌린다
            Locale.setDefault(original);
            Locale.setDefault(Locale.Category.FORMAT, originalFormat);
            Locale.setDefault(Locale.Category.DISPLAY, originalDisplay);
        }
    }

    @Test
    void 연속으로_받아도_번호가_겹치지_않는다() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            ids.add(generator.next());
        }

        assertThat(new HashSet<>(ids)).hasSize(100);
        assertThat(ids).allMatch(id -> id.matches("M202612345U\\d{9}"));
        assertThat(ids.getLast()).isEqualTo("M202612345U000000100");
    }

    @Test
    void 일련번호가_9자리를_넘으면_잘라_쓰지_않고_멈춘다() {
        jdbcClient.sql("ALTER SEQUENCE sq_bank_dlng_id RESTART WITH 1000000000").update();

        assertThatThrownBy(generator::next).isInstanceOf(IllegalStateException.class);
    }
}
