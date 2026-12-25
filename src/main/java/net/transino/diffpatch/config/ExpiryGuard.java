package net.transino.diffpatch.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 版本有效期检查。
 *
 * <p>有效期写在 {@code application.yml} 的 {@code diff-patch.expire-date}（格式 {@code yyyy-MM-dd}，
 * 含当天有效）。启动时打一行提示，运行期每次真正干活（选路径、上传、生成补丁）前都会再查一次，
 * 过期就统一返回「该版本已经过期，请使用新版本」，避免只靠启动那一次判断。</p>
 *
 * <p>配置留空或写错格式时不拦截（只在日志里告警），避免一行配置写错把工具彻底锁死。</p>
 */
@Component
public class ExpiryGuard {

    private static final Logger log = LoggerFactory.getLogger(ExpiryGuard.class);

    /** 过期提示语，页面和后端共用同一句 */
    public static final String EXPIRED_TEXT = "该版本已经过期，请使用新版本";

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /** 有效期（含当天）；null 表示不限制 */
    private final LocalDate expireDate;

    @Autowired
    public ExpiryGuard(DiffPatchProperties properties) {
        this(properties.getExpireDate());
    }

    /** 供单元测试直接传日期字符串用（不加 @Autowired，Spring 用上面那个构造器） */
    ExpiryGuard(String rawExpireDate) {
        this.expireDate = parse(rawExpireDate);
        if (this.expireDate == null) {
            log.info("未配置有效期（diff-patch.expire-date 为空或格式不对），本次不做版本过期限制");
        } else {
            log.info("本版本有效期至 {}（含当天），启动与运行时都会检查", getExpireDateText());
        }
    }

    /** 今天是否已过期 */
    public boolean isExpired() {
        return expireDate != null && LocalDate.now().isAfter(expireDate);
    }

    /** 有效期文本（yyyy-MM-dd），未配置返回空串 */
    public String getExpireDateText() {
        return expireDate == null ? "" : expireDate.format(DATE_FORMAT);
    }

    /** 过期时的提示语；未过期返回空串 */
    public String getExpiredMessage() {
        if (!isExpired()) {
            return "";
        }
        return EXPIRED_TEXT + "（有效期至 " + getExpireDateText() + "）";
    }

    /**
     * 解析有效期：支持 {@code 2027-12-31}、{@code 2027/12/31}、{@code 2027-12-31 23:59:59}、
     * {@code 2027-12-31T23:59:59}，只取日期部分。解析不了返回 null（表示不限制）。
     */
    static LocalDate parse(String raw) {
        if (raw == null) {
            return null;
        }
        String text = raw.trim().replace('/', '-');
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() > 10) {
            text = text.substring(0, 10);
        }
        try {
            return LocalDate.parse(text, DATE_FORMAT);
        } catch (RuntimeException e) {
            log.warn("有效期格式不对（{}），请写成 yyyy-MM-dd，本次不做版本过期限制", raw);
            return null;
        }
    }
}
