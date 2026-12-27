package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

class ExternalServiceErrorsTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void classifiesWechatIpWhitelistErrors() throws Exception {
        JsonNode response = objectMapper.readTree("""
                {"errcode":40164,"errmsg":"invalid ip 1.2.3.4, not in whitelist rid: abc"}
                """);

        assertThatThrownBy(() -> ExternalServiceErrors.throwIfWechatError("get access_token", response))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("IP")
                .hasMessageContaining("40164");
    }

    @Test
    void classifiesQwenIpRestrictionHttpErrors() {
        HttpClientErrorException error = httpError("""
                {"code":"AccessDenied","message":"client ip is not in whitelist","request_id":"req-1"}
                """);

        ExternalServiceException exception = ExternalServiceErrors.qwenHttp("generate text", error, objectMapper);

        assertThat(exception)
                .hasMessageContaining("Qwen")
                .hasMessageContaining("IP")
                .hasMessageContaining("AccessDenied");
    }

    @Test
    void classifiesWechatNoHeaderIoErrorsSeparatelyFromWhitelistErrors() {
        ResourceAccessException error = new ResourceAccessException(
                "I/O error on POST request for \"https://api.weixin.qq.com/cgi-bin/material/add_material\": "
                        + "HTTP/1.1 header parser received no bytes");

        ExternalServiceException exception = ExternalServiceErrors.wechatIo("upload cover material", error);

        assertThat(exception)
                .hasMessageContaining("api.weixin.qq.com")
                .hasMessageContaining("no bytes")
                .hasMessageNotContaining("40164");
        assertThat(ExternalServiceErrors.isRetryableIo(error)).isTrue();
    }

    @Test
    void classifiesWechatEmptyHttp412SeparatelyFromWhitelistErrors() {
        HttpClientErrorException error = HttpClientErrorException.create(
                HttpStatus.PRECONDITION_FAILED,
                "Precondition Failed",
                HttpHeaders.EMPTY,
                new byte[0],
                StandardCharsets.UTF_8);

        ExternalServiceException exception = ExternalServiceErrors.wechatHttp("upload cover material", error, objectMapper);

        assertThat(exception)
                .hasMessageContaining("HTTP 412")
                .hasMessageNotContaining("40164");
    }

    private HttpClientErrorException httpError(String body) {
        return HttpClientErrorException.create(
                HttpStatus.FORBIDDEN,
                "Forbidden",
                HttpHeaders.EMPTY,
                body.getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8);
    }
}
