package org.wwz.ai.test.application.auth;

import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.wwz.ai.application.auth.IAuthApplicationService;
import org.wwz.ai.trigger.http.auth.AuthController;
import org.wwz.ai.trigger.http.auth.AuthValidationExceptionHandler;
import org.wwz.ai.trigger.http.auth.mapper.AuthHttpMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 注册/登录边界必须真正执行 Bean Validation，而不是只留注解。
 */
public class AuthValidationTest {

    @Test
    public void blankRegisterRequestIsRejectedAtBoundary() throws Exception {
        MockMvc mockMvc = mockMvc();

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("0002"));
    }

    @Test
    public void blankLoginPasswordIsRejectedAtBoundary() throws Exception {
        MockMvc mockMvc = mockMvc();

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loginName\":\"alice\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("0002"));
    }

    private MockMvc mockMvc() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        AuthController controller = new AuthController(
                Mockito.mock(IAuthApplicationService.class),
                new AuthHttpMapper(),
                false,
                "Lax");
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new AuthValidationExceptionHandler())
                .setValidator(validator)
                .build();
    }
}
