package com.br.trade.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.auth.CurrentUserArgumentResolver;
import com.br.common.error.GlobalExceptionHandler;
import com.br.common.web.GatewayHeaders;
import com.br.trade.dto.openbanking.OpenBankingMode;
import com.br.trade.dto.openbanking.StartRegistrationResponse;
import com.br.trade.service.OpenBankingRegistrationService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OpenBankingRegistrationControllerTest {

    private final OpenBankingRegistrationService service = mock(OpenBankingRegistrationService.class);
    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new OpenBankingRegistrationController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .setCustomArgumentResolvers(new CurrentUserArgumentResolver())
            .build();

    @Test
    void 정상_요청이면_201과_응답_칸_5개를_준다() throws Exception {
        when(service.startRegistration(any(), any()))
                .thenReturn(new StartRegistrationResponse(OpenBankingMode.MOCK, null, null, null, true));

        mockMvc.perform(post("/api/v1/openbanking/registrations")
                        .header(GatewayHeaders.USER_ID, "1")
                        .header(GatewayHeaders.USER_ROLE, "USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"SIGNUP\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.mode").value("MOCK"))
                .andExpect(jsonPath("$.registered").value(true))
                .andExpect(jsonPath("$.authorizeUrl").isEmpty())
                .andExpect(jsonPath("$.state").isEmpty())
                .andExpect(jsonPath("$.expiresAt").isEmpty());
    }

    @Test
    void purpose가_없으면_400과_공통_오류_모양을_준다() throws Exception {
        mockMvc.perform(post("/api/v1/openbanking/registrations")
                        .header(GatewayHeaders.USER_ID, "1")
                        .header(GatewayHeaders.USER_ROLE, "USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").exists())
                .andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("purpose"));
    }
}
