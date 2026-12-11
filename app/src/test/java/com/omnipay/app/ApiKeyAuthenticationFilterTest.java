package com.omnipay.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.omnipay.identity.Merchants;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class ApiKeyAuthenticationFilterTest {

    @AfterEach
    void forgetCaller() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void withNoAdminTokenConfiguredNobodyIsAdmin() throws Exception {
        Merchants merchants = mock(Merchants.class);
        when(merchants.authenticate("")).thenReturn(Optional.empty());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer ");

        new ApiKeyAuthenticationFilter(merchants, "")
                .doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void aShortAdminTokenStopsTheApplicationStarting() {
        assertThatThrownBy(() -> new ApiKeyAuthenticationFilter(mock(Merchants.class), "short"))
                .isInstanceOf(IllegalStateException.class);
    }
}
