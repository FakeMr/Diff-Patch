package net.transino.diffpatch.config;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 版本有效期检查：有效期内可以使用，过了有效期（含当天仍有效）就提示换新版本。
 */
class ExpiryGuardTest {

    @Test
    void dateInTheFutureIsNotExpired() {
        LocalDate future = LocalDate.now().plusDays(3);
        ExpiryGuard guard = new ExpiryGuard(future.toString());

        assertThat(guard.isExpired()).isFalse();
        assertThat(guard.getExpireDateText()).isEqualTo(future.toString());
        assertThat(guard.getExpiredMessage()).isEmpty();
    }

    @Test
    void todayIsStillValid() {
        ExpiryGuard guard = new ExpiryGuard(LocalDate.now().toString());
        assertThat(guard.isExpired()).isFalse();
    }

    @Test
    void pastDateIsExpiredWithExpectedText() {
        ExpiryGuard guard = new ExpiryGuard("2000-01-01");

        assertThat(guard.isExpired()).isTrue();
        assertThat(guard.getExpiredMessage())
                .contains("该版本已经过期，请使用新版本")
                .contains("2000-01-01");
    }

    @Test
    void blankOrBrokenValueMeansNoLimit() {
        assertThat(new ExpiryGuard("").isExpired()).isFalse();
        assertThat(new ExpiryGuard("   ").isExpired()).isFalse();
        // 写错了不锁死工具，只告警
        assertThat(new ExpiryGuard("not-a-date").isExpired()).isFalse();
        // 成功解析时才返回非空
        assertThat(new ExpiryGuard("not-a-date").getExpireDateText()).isEmpty();
    }

    @Test
    void acceptsSlashAndDateTimeForm() {
        assertThat(ExpiryGuard.parse("2000/01/01 12:00:00")).isEqualTo(LocalDate.of(2000, 1, 1));
        assertThat(ExpiryGuard.parse("2000-01-01T12:00:00")).isEqualTo(LocalDate.of(2000, 1, 1));
        assertThat(ExpiryGuard.parse(" 2000-01-01 ")).isEqualTo(LocalDate.of(2000, 1, 1));
    }
}
