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
	void Kafka_테스트가_아니면_리스너가_꺼져_있다(@Autowired KafkaListenerEndpointRegistry registry) {
		assertThat(registry.getListenerContainers()).isNotEmpty().noneMatch(container -> container.isRunning());
	}

}
