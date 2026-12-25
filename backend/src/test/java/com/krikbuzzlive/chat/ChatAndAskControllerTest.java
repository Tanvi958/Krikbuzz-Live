package com.krikbuzzlive.chat;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.krikbuzzlive.ai.AskController;
import com.krikbuzzlive.ai.AskService;
import com.krikbuzzlive.auth.JwtAuthenticationFilter;
import com.krikbuzzlive.auth.JwtService;
import com.krikbuzzlive.auth.SecurityConfig;
import com.krikbuzzlive.auth.UserView;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest({ChatController.class, AskController.class})
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class})
class ChatAndAskControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private ChatService chatService;

    @MockitoBean
    private AskService askService;

    @Test
    void chatPostRequiresAuthAndMapsModerationAndRateLimitStatuses() throws Exception {
        UserView fan = new UserView(5L, "fan@example.com", "Fan", "fan");
        String token = jwtService.issueToken(fan);

        when(chatService.postMessage(eq(fan), eq("demo"), eq("Nice shot!")))
                .thenReturn(new ChatMessage("chat", 1L, "demo", 5L, "Fan", "Nice shot!", Instant.EPOCH));
        when(chatService.postMessage(eq(fan), eq("demo"), eq("abusive text")))
                .thenThrow(new ChatService.ModerationBlockedException("Blocked"));
        when(chatService.postMessage(eq(fan), eq("demo"), eq("spam")))
                .thenThrow(new ChatService.RateLimitExceededException("Rate limited", 10));
        when(chatService.postMessage(eq(fan), eq("demo"), eq("outage")))
                .thenThrow(new ChatService.ModerationUnavailableException("Unavailable", null));

        mockMvc.perform(post("/api/matches/demo/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Nice shot!\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/matches/demo/chat")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Nice shot!\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.message.type").value("chat"))
                .andExpect(jsonPath("$.message.text").value("Nice shot!"));

        mockMvc.perform(post("/api/matches/demo/chat")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"abusive text\"}"))
                .andExpect(status().isUnprocessableEntity());

        mockMvc.perform(post("/api/matches/demo/chat")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"spam\"}"))
                .andExpect(status().isTooManyRequests());

        mockMvc.perform(post("/api/matches/demo/chat")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"outage\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.retryable").value(true));
    }

    @Test
    void chatHistoryAndAskEndpointWorkPublicly() throws Exception {
        when(chatService.getHistory("demo", 0L, 50)).thenReturn(List.of(
                new ChatMessage("chat", 2L, "demo", 5L, "Fan", "What a six!", Instant.EPOCH)
        ));
        when(askService.ask("demo", "What is the score?"))
                .thenReturn(new AskService.AskResponse("In the 1st innings of India vs Australia — Live Demo, India are 12/0 after 1.2 overs."));

        mockMvc.perform(get("/api/matches/demo/chat"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].text").value("What a six!"));

        mockMvc.perform(post("/api/matches/demo/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"What is the score?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("In the 1st innings of India vs Australia — Live Demo, India are 12/0 after 1.2 overs."));
    }
}
