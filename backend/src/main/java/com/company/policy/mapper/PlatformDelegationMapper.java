package com.company.policy.mapper;

import com.company.policy.dto.ChannelPlatform;
import com.company.policy.vo.PlatformTeam;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface PlatformDelegationMapper {
    String COLUMNS =
            """
            SELECT id,perspective,platform_code,primary_user_id,primary_user_name,backup_user_id,backup_user_name,
                   started_by_name,started_at,end_at,ended_at,end_reason,ended_by_name FROM platform_delegation
            """;

    record Row(
            long id,
            String perspective,
            String platformCode,
            long primaryUserId,
            String primaryUserName,
            long backupUserId,
            String backupUserName,
            String startedByName,
            LocalDateTime startedAt,
            LocalDateTime endAt,
            LocalDateTime endedAt,
            String endReason,
            String endedByName) {
        public boolean activeAt(LocalDateTime at) {
            return endedAt == null && !at.isBefore(startedAt) && !at.isAfter(endAt);
        }

        public PlatformTeam.Delegation view(LocalDateTime at) {
            boolean expired = endedAt == null && at.isAfter(endAt);
            return new PlatformTeam.Delegation(
                    Long.toString(id),
                    primaryUserName,
                    Long.toString(backupUserId),
                    backupUserName,
                    startedByName,
                    startedAt,
                    endAt,
                    expired ? endAt.plusSeconds(1) : endedAt,
                    expired ? "EXPIRED" : endReason,
                    endedByName);
        }
    }

    @Select(
            COLUMNS
                    + " WHERE tenant_key=#{tenant} AND open_slot=1 AND started_at <= #{now} AND end_at >= #{now}")
    List<Row> active(String tenant, LocalDateTime now);

    @Select(COLUMNS + " WHERE " + UserPlatformMapper.SCOPE + " AND open_slot=1")
    Row open(String tenant, ChannelPlatform scope);

    @Select(COLUMNS + " WHERE " + UserPlatformMapper.SCOPE + " ORDER BY id DESC")
    List<Row> history(String tenant, ChannelPlatform scope);

    @Insert(
            """
            INSERT INTO platform_delegation(tenant_key,perspective,platform_code,primary_user_id,
                        primary_user_name,backup_user_id,backup_user_name,started_by,started_by_name,started_at,end_at)
            VALUES(#{tenant},#{scope.perspective},#{scope.platformCode},#{primaryId},#{primaryName},#{backupId},
                   #{backupName},#{actorId},#{actorName},#{now},#{endAt})
            """)
    void insert(
            String tenant,
            ChannelPlatform scope,
            long primaryId,
            String primaryName,
            long backupId,
            String backupName,
            long actorId,
            String actorName,
            LocalDateTime now,
            LocalDateTime endAt);

    @Update(
            "UPDATE platform_delegation SET ended_at=#{at},end_reason=#{reason},ended_by=#{actorId},ended_by_name=#{actorName} WHERE "
                    + UserPlatformMapper.SCOPE
                    + " AND id=#{id} AND ended_at IS NULL")
    int finish(
            String tenant,
            ChannelPlatform scope,
            long id,
            LocalDateTime at,
            String reason,
            Long actorId,
            String actorName);
}
