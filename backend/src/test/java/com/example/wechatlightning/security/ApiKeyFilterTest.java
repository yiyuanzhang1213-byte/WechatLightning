package com.example.wechatlightning.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.wechatlightning.config.AppProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ApiKeyFilterTest {

    private static final String KEY = "test-local-api-key";

    private ApiKeyFilter filter(String configuredKey) {
        return new ApiKeyFilter(new AppProperties(false, configuredKey), new ObjectMapper());
    }

    private MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        return request;
    }

    @Test
    void rejectsProtectedEndpointWithoutKey() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/articles");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter(KEY).doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getContentAsString()).contains("X-API-Key");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void rejectsWrongOrPrefixKey() throws Exception {
        for (String candidate : new String[] {"wrong", KEY + "-suffix", KEY.substring(0, KEY.length() - 1)}) {
            MockHttpServletRequest request = request("POST", "/api/articles/generate");
            request.addHeader(ApiKeyFilter.API_KEY_HEADER, candidate);
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter(KEY).doFilter(request, response, chain);

            assertThat(response.getStatus()).as("candidate: %s", candidate).isEqualTo(401);
            assertThat(chain.getRequest()).isNull();
        }
    }

    @Test
    void acceptsCorrectKey() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/articles");
        request.addHeader(ApiKeyFilter.API_KEY_HEADER, KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter(KEY).doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
    }

    @Test
    void allowsHealthAndImageProxyGetAnonymously() throws Exception {
        for (String[] call : new String[][] {{"GET", "/api/system/health"}, {"GET", "/api/image-proxy"}}) {
            MockHttpServletRequest request = request(call[0], call[1]);
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();

            filter(KEY).doFilter(request, response, chain);

            assertThat(chain.getRequest()).as("uri: %s", call[1]).isNotNull();
        }
        MockHttpServletRequest postProxy = request("POST", "/api/image-proxy");
        MockFilterChain postChain = new MockFilterChain();
        filter(KEY).doFilter(postProxy, new MockHttpServletResponse(), postChain);
        assertThat(postChain.getRequest()).isNull();
    }

    @Test
    void allowsCorsPreflightWithoutKey() throws Exception {
        MockHttpServletRequest request = request("OPTIONS", "/api/articles/generate");
        MockFilterChain chain = new MockFilterChain();

        filter(KEY).doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void disabledWhenKeyBlank() throws Exception {
        for (String configured : new String[] {null, "", "   "}) {
            MockHttpServletRequest request = request("GET", "/api/system/wechat");
            MockFilterChain chain = new MockFilterChain();

            filter(configured).doFilter(request, new MockHttpServletResponse(), chain);

            assertThat(chain.getRequest()).as("configured key: %s", configured).isNotNull();
        }
    }

    @Test
    void nonApiPathsArePassedThrough() throws Exception {
        MockHttpServletRequest request = request("GET", "/index.html");
        MockFilterChain chain = new MockFilterChain();

        filter(KEY).doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isNotNull();
    }
}
