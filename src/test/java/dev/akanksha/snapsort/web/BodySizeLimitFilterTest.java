package dev.akanksha.snapsort.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class BodySizeLimitFilterTest {

    private static final int TWO_MB = 2 * 1024 * 1024;

    @Test
    void rejectsBodiesOver2Mb() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/classify");
        req.setContent(new byte[TWO_MB + 1]);
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        new BodySizeLimitFilter().doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(413);
        assertThat(res.getContentType()).startsWith("application/problem+json");
        assertThat(res.getContentAsString()).contains("\"status\":413");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void letsBodiesAtTheLimitThrough() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/classify");
        req.setContent(new byte[TWO_MB]);
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        new BodySizeLimitFilter().doFilter(req, res, chain);

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(chain.getRequest()).isNotNull();
    }
}
