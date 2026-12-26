package com.krikbuzzlive.ai;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.krikbuzzlive.auth.JwtAuthenticationFilter;
import com.krikbuzzlive.auth.JwtService;
import com.krikbuzzlive.auth.SecurityConfig;
import com.krikbuzzlive.match.MatchRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(InningsSummaryController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class})
class InningsSummaryControllerTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private InningsSummaryRepository summaries;
    @MockitoBean private MatchRepository matches;

    @Test
    void exposesThreeSavedHighlightsWithoutRequiringFanAuthentication() throws Exception {
        when(matches.existsById("demo")).thenReturn(true);
        when(summaries.latest("demo")).thenReturn(Optional.of(new InningsSummaryRepository.Summary(
                "demo", 3, "India", 420, "gemini", List.of("Final score", "Top scorer", "Highest-scoring over"))));

        mvc.perform(get("/api/matches/demo/innings-summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.innings").value(3))
                .andExpect(jsonPath("$.summary.source").value("gemini"))
                .andExpect(jsonPath("$.summary.highlights.length()").value(3));
    }
}
