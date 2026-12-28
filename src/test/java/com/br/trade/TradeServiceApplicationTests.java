package com.br.trade;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.FileSystemResource;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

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

	@Test
	void 확인_중_송금_정리는_테스트에서_저절로_돌지_않는다(@Autowired ScheduledTaskHolder tasks) {
		assertThat(tasks.getScheduledTasks()).extracting(ScheduledTask::toString)
				.anyMatch(task -> task.contains("OutboxRelay"))
				.noneMatch(task -> task.contains("TransferRecoveryScheduler"));
	}

	@Test
	void 확인_중_송금_정리는_테스트가_아니면_매분_0초에_돈다() throws IOException {
		Object cron = new YamlPropertySourceLoader()
				.load("main", new FileSystemResource("src/main/resources/application.yaml")).getFirst()
				.getProperty("br.transfer.recovery-cron");

		assertThat(cron).isEqualTo("0 * * * * *");
	}

	@Test
	void 예약_작업_스레드는_3개다(@Autowired ThreadPoolTaskScheduler scheduler) {
		assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(3);
	}

}
