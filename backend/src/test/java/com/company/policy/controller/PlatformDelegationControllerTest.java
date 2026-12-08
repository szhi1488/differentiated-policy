package com.company.policy.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.company.policy.RbacFixture;
import com.company.policy.service.AuthorizationService;
import com.company.policy.service.ExecutionNotices;
import com.company.policy.service.LoginSessionService;
import com.company.policy.vo.AuthSessionResponse;
import com.company.policy.vo.CurrentUserResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(
        properties = {
            "spring.config.import=",
            "feishu.tenant-key=delegation-company",
            "spring.datasource.url=jdbc:h2:mem:delegation-admin;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"
        })
@AutoConfigureMockMvc
class PlatformDelegationControllerTest {
    private static final String TENANT = "delegation-company";
    private static final String TEAMS = "/api/admin/users/platform-assignments";
    private static final String TEAM = TEAMS + "/RETAIL/JD";
    private static final String SHIFTS = TEAM + "/delegations";
    private static final String END = "2026-12-02T18:00:00";
    private static final Instant START = Instant.parse("2026-12-02T09:00:00Z");
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired AuthorizationService roles;
    @Autowired LoginSessionService sessions;
    @MockitoBean Clock clock;
    @MockitoBean ExecutionNotices notices;
    private MockHttpSession admin;

    @BeforeEach
    void setup() throws Exception {
        when(clock.instant()).thenReturn(START);
        jdbc.update("DELETE FROM platform_delegation");
        jdbc.update("DELETE FROM user_platform_assignment");
        jdbc.update("DELETE FROM platform_team");
        jdbc.update("DELETE FROM sys_user_role");
        jdbc.update("DELETE FROM user_info");
        roles.ensureDefaults(TENANT);
        for (int id = 1; id <= 4; id++) {
            jdbc.update(
                    "INSERT INTO user_info(id,tenant_key,open_id,name) VALUES(?,?,?,?)",
                    id,
                    TENANT,
                    "open-" + id,
                    "同事" + id);
            RbacFixture.setRole(jdbc, id, id == 1 ? "ADMIN" : "OPERATIONS");
        }
        admin = session(1);
        mvc.perform(
                        write(
                                put(TEAM),
                                Map.of(
                                        "expectedVersion",
                                        0,
                                        "members",
                                        List.of(
                                                Map.of("userId", "2", "memberKind", "SUBMITTER"),
                                                Map.of("userId", "3", "memberKind", "BACKUP"),
                                                Map.of("userId", "4", "memberKind", "MEMBER")))))
                .andExpect(status().isNoContent());
    }

    private MockHttpSession session(int id) {
        var request = new MockHttpServletRequest();
        sessions.establish(
                request,
                new AuthSessionResponse(
                        new CurrentUserResponse(
                                "" + id,
                                "open-" + id,
                                TENANT,
                                "同事" + id,
                                List.of(),
                                List.of(),
                                null),
                        START.plusSeconds(86400)));
        return (MockHttpSession) request.getSession(false);
    }

    private MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder builder, Object body)
            throws Exception {
        return builder.session(admin)
                .header("Origin", "http://localhost:5173")
                .header("X-Policy-Request", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body));
    }

    private MockHttpServletRequestBuilder start(int version, String backup, String end)
            throws Exception {
        return write(
                post(SHIFTS),
                Map.of("expectedVersion", version, "backupUserId", backup, "endAt", end));
    }

    @Test
    void naturalExpiryIsInclusiveAndANewShiftPreservesThePriorAudit() throws Exception {
        mvc.perform(start(1, "3", END)).andExpect(status().isNoContent());
        when(clock.instant()).thenReturn(START.plusSeconds(3600));
        mvc.perform(get(TEAMS).session(admin))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$[?(@.platformCode=='JD')].currentSubmitterId")
                                .value(org.hamcrest.Matchers.contains("3")));
        when(clock.instant()).thenReturn(START.plusSeconds(3601));
        mvc.perform(get(TEAMS).session(admin))
                .andExpect(
                        jsonPath("$[?(@.platformCode=='JD')].currentSubmitterId")
                                .value(org.hamcrest.Matchers.contains("2")));
        mvc.perform(get(SHIFTS).session(admin))
                .andExpect(jsonPath("$[0].endedAt").value("2026-12-02T18:00:01"))
                .andExpect(jsonPath("$[0].endReason").value("EXPIRED"));
        mvc.perform(start(2, "3", "2026-12-02T19:00:00")).andExpect(status().isNoContent());
        var id = jdbc.queryForObject("SELECT MAX(id) FROM platform_delegation", Long.class);
        mvc.perform(write(post(SHIFTS + "/" + id + "/end"), Map.of("expectedVersion", 3.5)))
                .andExpect(status().isBadRequest());
        mvc.perform(get(SHIFTS).session(admin))
                .andExpect(jsonPath("$[0].endReason").doesNotExist());
        mvc.perform(write(post(SHIFTS + "/" + id + "/end"), Map.of("expectedVersion", 3)))
                .andExpect(status().isNoContent());
        mvc.perform(get(SHIFTS).session(admin))
                .andExpect(jsonPath("$[0].id").value(id.toString()))
                .andExpect(jsonPath("$[0].endReason").value("MANUAL"))
                .andExpect(jsonPath("$[0].endedByName").value("同事1"))
                .andExpect(jsonPath("$[1].primaryUserName").value("同事2"))
                .andExpect(jsonPath("$[1].backupUserName").value("同事3"))
                .andExpect(jsonPath("$[1].startedByName").value("同事1"))
                .andExpect(jsonPath("$[1].endReason").value("EXPIRED"));
        verify(notices, times(1)).platformChanged(eq(TENANT), any(), any(), any());
    }

    @Test
    void rejectsNonManagerIneligibleCandidateAndInvalidCutoff() throws Exception {
        mvc.perform(start(1, "3", END).session(session(3))).andExpect(status().isForbidden());
        mvc.perform(get(SHIFTS).session(session(3))).andExpect(status().isForbidden());
        mvc.perform(start(1, "2", END)).andExpect(status().isBadRequest());
        mvc.perform(start(1, "4", END)).andExpect(status().isBadRequest());
        mvc.perform(start(1, "3", "2026-12-02T17:00:00")).andExpect(status().isBadRequest());
        mvc.perform(start(1, "3", "9999-12-31T23:59:59")).andExpect(status().isBadRequest());
        mvc.perform(
                        write(
                                post(SHIFTS),
                                Map.of("expectedVersion", 1.5, "backupUserId", "3", "endAt", END)))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        write(
                                post(SHIFTS),
                                Map.of("expectedVersion", 1, "backupUserId", 3, "endAt", END)))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        write(
                                post(SHIFTS),
                                Map.of(
                                        "expectedVersion",
                                        1,
                                        "backupUserId",
                                        "3",
                                        "endAt",
                                        20261202)))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_delegation", Integer.class))
                .isZero();
    }

    @Test
    void disablingAndReenablingBackupDoesNotReviveShift() throws Exception {
        mvc.perform(start(1, "3", END)).andExpect(status().isNoContent());
        mvc.perform(
                        write(
                                patch("/api/admin/users/3/status"),
                                Map.of("expectedVersion", 1, "status", "DISABLED")))
                .andExpect(status().isOk());
        mvc.perform(
                        write(
                                patch("/api/admin/users/3/status"),
                                Map.of("expectedVersion", 2, "status", "ENABLED")))
                .andExpect(status().isOk());
        mvc.perform(get(SHIFTS).session(admin))
                .andExpect(jsonPath("$[0].endReason").value("QUALIFICATION_CHANGED"))
                .andExpect(jsonPath("$[0].backupUserName").value("同事3"));
        mvc.perform(get(TEAMS).session(admin))
                .andExpect(
                        jsonPath("$[?(@.platformCode=='JD')].currentSubmitterId")
                                .value(org.hamcrest.Matchers.contains("2")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void teamEditOnlyEndsTheShiftForPrimaryOrBackupChanges(boolean replacePrimary)
            throws Exception {
        mvc.perform(start(1, "3", END)).andExpect(status().isNoContent());
        var primary = Map.of("userId", "2", "memberKind", "SUBMITTER");
        var backup = Map.of("userId", "3", "memberKind", "BACKUP");
        mvc.perform(
                        write(
                                put(TEAM),
                                Map.of("expectedVersion", 2, "members", List.of(primary, backup))))
                .andExpect(status().isNoContent());
        mvc.perform(get(SHIFTS).session(admin))
                .andExpect(jsonPath("$[0].endReason").doesNotExist());
        var updated =
                replacePrimary
                        ? List.of(Map.of("userId", "4", "memberKind", "SUBMITTER"), backup)
                        : List.of(primary);
        mvc.perform(write(put(TEAM), Map.of("expectedVersion", 3, "members", updated)))
                .andExpect(status().isNoContent());
        mvc.perform(start(3, "3", END)).andExpect(status().isConflict());
        mvc.perform(get(SHIFTS).session(admin))
                .andExpect(jsonPath("$[0].endReason").value("QUALIFICATION_CHANGED"));
        mvc.perform(get(TEAMS).session(admin))
                .andExpect(
                        jsonPath("$[?(@.platformCode=='JD')].currentSubmitterId")
                                .value(org.hamcrest.Matchers.contains(replacePrimary ? "4" : "2")));
    }

    @Test
    void transferringBackupToPurchasingEndsShiftAndDeniesStaleStart() throws Exception {
        mvc.perform(start(1, "3", END)).andExpect(status().isNoContent());
        mvc.perform(
                        write(
                                patch("/api/admin/users/3/roles"),
                                Map.of("expectedVersion", 1, "roleCodes", List.of("PURCHASE"))))
                .andExpect(status().isOk());
        mvc.perform(start(2, "3", END)).andExpect(status().isConflict());
        mvc.perform(start(3, "3", END)).andExpect(status().isBadRequest());
        mvc.perform(get(SHIFTS).session(admin))
                .andExpect(jsonPath("$[0].endReason").value("QUALIFICATION_CHANGED"));
    }

    @Test
    void concurrentStartsUseOnlyOneVersionAndFailedWriteRollsBack() throws Exception {
        jdbc.execute(
                "ALTER TABLE platform_team ADD CONSTRAINT test_stop_advance CHECK (version <= 1)");
        try {
            mvc.perform(start(1, "3", END)).andExpect(status().is5xxServerError());
        } finally {
            jdbc.execute("ALTER TABLE platform_team DROP CONSTRAINT test_stop_advance");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_delegation", Integer.class))
                .isZero();
        var together = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> submit =
                    () -> {
                        together.await(5, TimeUnit.SECONDS);
                        return mvc.perform(start(1, "3", END))
                                .andReturn()
                                .getResponse()
                                .getStatus();
                    };
            var first = executor.submit(submit);
            var second = executor.submit(submit);
            together.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(204, 409);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM platform_delegation", Integer.class))
                    .isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }
}
