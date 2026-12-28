package com.br.trade;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class TradeServiceApplicationTests {

	@Test
	void contextLoads() {
	}

	@Test
	void 기본_설정이면_이벤트를_받는_리스너가_없다(@Autowired KafkaListenerEndpointRegistry registry) {
		assertThat(registry.getListenerContainers()).isEmpty();
	}

}
