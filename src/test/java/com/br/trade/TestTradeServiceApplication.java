package com.br.trade;

import org.springframework.boot.SpringApplication;

public class TestTradeServiceApplication {

	public static void main(String[] args) {
		SpringApplication.from(TradeServiceApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
