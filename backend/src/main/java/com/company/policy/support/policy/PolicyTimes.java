package com.company.policy.support.policy;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 政策办理与回读共用北京时间，精确到秒。 */
@Component
@RequiredArgsConstructor
public final class PolicyTimes {
    public static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'+08:00'")
                    .withResolverStyle(ResolverStyle.STRICT);

    private final Clock clock;

    public LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), BEIJING).withNano(0);
    }

    public static String formatTime(LocalDateTime value) {
        return value == null ? null : value.format(FORMAT);
    }
}
