package com.krikbuzzlive.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.krikbuzzlive.match.BallEvent;
import com.krikbuzzlive.match.MatchController;
import com.krikbuzzlive.match.MatchService;
import com.krikbuzzlive.prediction.LeaderboardController;
import com.krikbuzzlive.prediction.LeaderboardEntry;
import com.krikbuzzlive.prediction.PredictionController;
import com.krikbuzzlive.prediction.PredictionRecord;
import com.krikbuzzlive.prediction.PredictionService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest({AuthController.class, MatchController.class, PredictionController.class, LeaderboardController.class})
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, AuthService.class})
class AuthAndPermissionsTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private MatchService matchService;

    @MockitoBean
    private PredictionService predictionService;

    @Test
    void signupIgnoresRoleFieldAndReturnsTokenAndFanUser() throws Exception {
        when(userRepository.createFan(eq("newfan@example.com"), eq("New Fan"), any()))
                .thenAnswer(inv -> new UserAccount(42L, "newfan@example.com", "New Fan", inv.getArgument(2), "fan"));

        mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"newfan@example.com","password":"secret123","name":"New Fan","role":"admin"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").isString())
                .andExpect(jsonPath("$.user.id").value(42))
                .andExpect(jsonPath("$.user.displayName").value("New Fan"))
                .andExpect(jsonPath("$.user.role").value("fan"));
    }

    @Test
    void simulateRequiresAdminRole() throws Exception {
        UserView fan = new UserView(1L, "fan@example.com", "Fan", "fan");
        UserView admin = new UserView(2L, "admin@example.com", "Admin", "admin");
        String fanToken = jwtService.issueToken(fan);
        String adminToken = jwtService.issueToken(admin);

        BallEvent ball = new BallEvent(
                "ball", "demo", 1, 1, 0, 1, "0.1", "India", "Australia",
                4, 4, 0, null, true, false, null, "R. Sharma", "M. Starc",
                "FOUR!", 4, 0, 1, "0.1", 24.0, Instant.EPOCH
        );
        when(matchService.matchExists("demo")).thenReturn(true);
        when(matchService.generateAndPublishNextBall("demo")).thenReturn(ball);

        mockMvc.perform(post("/api/matches/demo/simulate"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header("Authorization", "Bearer " + fanToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/matches/demo/simulate")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ball.type").value("ball"))
                .andExpect(jsonPath("$.ball.seq").value(1));
    }

    @Test
    void predictionsRequireAuthAndHandleDuplicates() throws Exception {
        UserView fan = new UserView(10L, "fan@example.com", "Fan", "fan");
        String fanToken = jwtService.issueToken(fan);
        PredictionRecord created = new PredictionRecord(
                99L, 10L, "demo", 1, 2, "6-10", "pending", null, null, 0, Instant.EPOCH, null
        );

        when(predictionService.submitPrediction(eq(fan), eq("demo"), eq(1), eq(2), eq("6-10")))
                .thenReturn(created)
                .thenThrow(new PredictionService.PredictionConflictException("You already submitted a prediction"));

        mockMvc.perform(post("/api/matches/demo/predictions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"innings\":1,\"over\":2,\"bucket\":\"6-10\"}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"innings\":1,\"over\":2,\"bucket\":\"6-10\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.prediction.over").value(2))
                .andExpect(jsonPath("$.prediction.bucket").value("6-10"));

        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"innings\":1,\"over\":2,\"bucket\":\"6-10\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void leaderboardAndBallHistoryRemainPublic() throws Exception {
        when(predictionService.getLeaderboard(null)).thenReturn(List.of(
                new LeaderboardEntry(1, 10L, "Top Fan", 23, 3, 2, 1)
        ));
        when(matchService.getBallsSince("demo", 0)).thenReturn(Optional.of(List.of()));
        when(matchService.matchExists("demo")).thenReturn(true);
        when(predictionService.getLeaderboard("demo")).thenReturn(List.of(
                new LeaderboardEntry(1, 10L, "Top Fan", 10, 1, 1, 0)
        ));

        mockMvc.perform(get("/api/leaderboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.leaderboard[0].rank").value(1))
                .andExpect(jsonPath("$.leaderboard[0].points").value(23));

        mockMvc.perform(get("/api/matches/demo/balls?since=0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balls").isArray());

        mockMvc.perform(get("/api/matches/demo/leaderboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.leaderboard[0].points").value(10));
    }
}
