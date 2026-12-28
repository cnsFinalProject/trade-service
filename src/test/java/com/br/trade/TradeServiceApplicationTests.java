package com.br.trade;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"DISBURSE_LISTENER_ENABLED=true",
		"OPENBANKING_BASE_URL=http://localhost:9999", "OPENBANKING_API_KEY=fake-test-key-0000"})
class TradeServiceApplicationTests {

	@Test
	void contextLoads() {
	}

	@Test
	void 이벤트_받기를_켜는_값이_있어도_테스트에서는_리스너가_시작하지_않는다(@Autowired KafkaListenerEndpointRegistry registry) {
		assertThat(registry.getListenerContainers()).isNotEmpty().noneMatch(container -> container.isRunning());
	}

}
