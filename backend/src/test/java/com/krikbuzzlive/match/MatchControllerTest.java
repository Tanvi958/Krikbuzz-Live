package com.krikbuzzlive.match;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.krikbuzzlive.auth.JwtAuthenticationFilter;
import com.krikbuzzlive.auth.JwtService;
import com.krikbuzzlive.auth.SecurityConfig;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(MatchController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class})
class MatchControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MatchService matchService;

    @Test
    void listMatchesReturnsSeededDemoMatch() throws Exception {
        MatchSummary summary = new MatchSummary(
                "demo", "India vs Australia — Live Demo", "India", "Australia",
                "MCG, Melbourne", "live", 20, 1, 3, 10, 0, 3, "0.3", 20.0, 1, 1, Instant.EPOCH
        );
        when(matchService.listMatches()).thenReturn(List.of(summary));

        mockMvc.perform(get("/api/matches"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matches[0].id").value("demo"))
                .andExpect(jsonPath("$.matches[0].lastSeq").value(3))
                .andExpect(jsonPath("$.matches[0].runs").value(10))
                .andExpect(jsonPath("$.matches[0].overs").value("0.3"))
                .andExpect(jsonPath("$.matches[0].openPredictionInnings").value(1))
                .andExpect(jsonPath("$.matches[0].openPredictionOver").value(1));
    }

    @Test
    void getBallsReturnsHistoryWrapperStrictlyAfterSince() throws Exception {
        BallEvent ball = new BallEvent(
                "ball", "demo", 3, 1, 0, 3, "0.3", "India", "Australia",
                4, 4, 0, null, true, false, null, "R. Sharma", "M. Starc",
                "FOUR!", 10, 0, 3, "0.3", 20.0, Instant.EPOCH
        );
        when(matchService.getBallsSince("demo", 2)).thenReturn(Optional.of(List.of(ball)));

        mockMvc.perform(get("/api/matches/demo/balls").param("since", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balls[0].type").value("ball"))
                .andExpect(jsonPath("$.balls[0].seq").value(3))
                .andExpect(jsonPath("$.balls.length()").value(1));
    }

    @Test
    void getBallsRejectsNegativeSinceAndMissingMatch() throws Exception {
        when(matchService.getBallsSince("missing", 0)).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/matches/demo/balls").param("since", "-1"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/matches/missing/balls").param("since", "0"))
                .andExpect(status().isNotFound());
    }
}
