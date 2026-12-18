package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.br.common.auth.AuthUser;
import com.br.common.auth.UserRole;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.OpenBankingMode;
import com.br.trade.dto.openbanking.RegistrationPurpose;
import com.br.trade.dto.openbanking.StartRegistrationRequest;
import com.br.trade.dto.openbanking.StartRegistrationResponse;
import com.br.trade.repository.OpenBankingUserTokenRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OpenBankingRegistrationServiceTest {

    private final OpenBankingRegistrationService service = new OpenBankingRegistrationService(
            new OpenBankingProperties(OpenBankingMode.MOCK, ""),
            mock(OpenBankingUserTokenRepository.class),
            mock(RegistrationStateStore.class)
    );
    private final AuthUser user = new AuthUser(1L, UserRole.USER, null, null);

    @ParameterizedTest(name = "{0}")
    @EnumSource(RegistrationPurpose.class)
    void MOCK이면_가입과_변경_모두_등록됨으로_답하고_웹뷰_칸은_비운다(RegistrationPurpose purpose) {
        StartRegistrationResponse response = service.startRegistration(user, new StartRegistrationRequest(purpose));

        assertThat(response.mode()).isEqualTo(OpenBankingMode.MOCK);
        assertThat(response.registered()).isTrue();
        assertThat(response.authorizeUrl()).isNull();
        assertThat(response.state()).isNull();
        assertThat(response.expiresAt()).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(RegistrationPurpose.class)
    void MOCK은_두_번_불러도_같은_응답이다(RegistrationPurpose purpose) {
        StartRegistrationRequest request = new StartRegistrationRequest(purpose);

        assertThat(service.startRegistration(user, request)).isEqualTo(service.startRegistration(user, request));
    }
}
