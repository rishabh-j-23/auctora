package dev.auctora;

import dev.auctora.common.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class GlobalExceptionHandlerTest {

    @RestController
    static class SseController {
        @GetMapping(value = "/sse", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        public void sse() {
            throw new AsyncRequestTimeoutException();
        }
    }

    @Test
    void sseAsyncTimeoutReturnsNoContentWithoutWritingJson() throws Exception {
        GlobalExceptionHandler advice = new GlobalExceptionHandler() {
            @Override
            public ResponseEntity<?> handleOther(Exception ex, HttpServletResponse response) {
                throw new AssertionError("handleOther should not catch SSE async timeout");
            }
        };
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new SseController())
                .setControllerAdvice(advice)
                .build();

        MvcResult result = mvc.perform(get("/sse").accept(MediaType.TEXT_EVENT_STREAM)).andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(204);
        assertThat(result.getResponse().getContentAsString()).isEmpty();
    }

    @Test
    void unhandledErrorOnCommittedSseResponseDoesNotAttemptJsonBody() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        response.setCommitted(true);

        ResponseEntity<?> out = new GlobalExceptionHandler().handleOther(new RuntimeException("boom"), response);
        assertThat(out.getBody()).isNull();
    }
}
