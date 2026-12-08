package com.company.policy.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.company.policy.dto.PolicyDraftRequest;
import com.company.policy.entity.PolicyTimeChange;
import com.company.policy.mapper.PolicyAmendmentMapper;
import com.company.policy.mapper.PolicyTimeChangeMapper;
import com.company.policy.support.policy.PolicySnapshotCodec;
import com.company.policy.vo.PolicyResponse.Snapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PolicyExecutionHistoryTest {
    private static final String START = "2026-06-01T00:00:00+08:00";
    private static final String END = "2026-06-30T00:00:00+08:00";
    private final PolicyTimeChangeMapper adjustments = mock(PolicyTimeChangeMapper.class);
    private final PolicyAmendmentMapper amendments = mock(PolicyAmendmentMapper.class);
    private final PolicyExecutionHistory history =
            new PolicyExecutionHistory(
                    adjustments, amendments, new PolicySnapshotCodec(), new ObjectMapper());
    private final PolicyDraftRequest signed =
            new PolicyDraftRequest(
                    null,
                    "BILLION",
                    List.of("PDD"),
                    null,
                    null,
                    null,
                    null,
                    START,
                    END,
                    null,
                    List.of(),
                    null);

    @ParameterizedTest
    @CsvSource({"4,2026-06-11T00:00:00+08:00", "6,2026-06-22T00:00:00+08:00"})
    void actualDeadlineUsesTheLatestChangeAcrossBothKindsOfRecord(
            int ordinaryVersion, String expected) {
        when(adjustments.history("company", 7, 2))
                .thenReturn(List.of(change("SHORTEN", ordinaryVersion, 22)));
        when(amendments.lastPeriod("company", 7, 2))
                .thenReturn(new PolicyAmendmentMapper.Period(day(1), day(11), 5));
        var detail = history.read("company", 7, 2, "APPROVED", signed);
        assertThat(detail.timeHistory().initialEnd()).isEqualTo(END);
        assertThat(detail.timeHistory().currentEnd()).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"TERMINATE,2026-06-05T00:00:00+08:00", "CANCEL,2026-06-15T00:00:00+08:00"})
    void aDateEditAfterClosureHasBothANominalAndAnActualDeadline(
            String direction, String expectedActual) {
        var closure = change(direction, 5, 15);
        when(adjustments.closureForRound("company", 7, 2)).thenReturn(closure);
        when(amendments.lastPeriod("company", 7, 2))
                .thenReturn(new PolicyAmendmentMapper.Period(day(2), day(5), 6));
        var revised =
                new Snapshot("7", "ZC-000007", "1", "原申请人", 2, signed, List.of())
                        .withPeriod("2026-06-02T00:00:00+08:00", "2026-06-05T00:00:00+08:00");
        assertThat(history.read("company", 7, 2, "APPROVED", signed).timeHistory().currentEnd())
                .isEqualTo(expectedActual);
        var editable = history.amendmentPeriod("company", 7, 2, revised, day(15));
        assertThat(editable.startTime()).isEqualTo("2026-06-02T00:00:00+08:00");
        assertThat(editable.endTime()).isEqualTo("2026-06-05T00:00:00+08:00");
    }

    @Test
    void aClosedRoundKeepsTheDeadlineThatAppliedJustBeforeItWasClosed() {
        var closure = change("TERMINATE", 7, 15);
        closure.setPreviousEnd(day(25));
        when(adjustments.closureForRound("company", 7, 2)).thenReturn(closure);
        when(amendments.lastPeriod("company", 7, 2))
                .thenReturn(new PolicyAmendmentMapper.Period(day(1), day(29), 5));
        var execution = new Snapshot("7", "ZC-000007", "1", "原申请人", 2, signed, List.of());
        assertThat(history.amendmentPeriod("company", 7, 2, execution, day(15)).endTime())
                .isEqualTo("2026-06-25T00:00:00+08:00");
    }

    private static PolicyTimeChange change(String direction, int version, int day) {
        var row = new PolicyTimeChange();
        row.setId(123L);
        row.setDirection(direction);
        row.setAfterRecordVersion(version);
        row.setActualEnd(day(day));
        row.setAttachmentJson("[]");
        return row;
    }

    private static LocalDateTime day(int day) {
        return LocalDateTime.of(2026, 6, day, 0, 0);
    }
}
