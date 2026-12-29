package org.unreal.modelrouter.auth.security.output;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 输出安全扫描配置（W3，v0.5.0 守得更牢）。
 *
 * <p>采用与 G10 注入检测（{@code trunkline.security.injection}）同款的启动期
 * {@code @ConfigurationProperties} 范式——<b>默认关闭灰度</b>（✅ D2 拍板：随版发布，
 * LOG→BLOCK 翻转另行验证），翻转 enabled 需重启生效；热改能力与 G10 规则热更
 * 一并列为后续增强，CHANGELOG 不得宣传热改。</p>
 *
 * <p>行为边界（open-core）：企业 jar 注册真实 {@code ModerationProvider} Bean 时，
 * OSS 内置判定自动退位，本配置键在企业部署下不生效——须写进 CHANGELOG。</p>
 *
 * @author Trunkline Team
 */
@Data
@Component
@ConfigurationProperties(prefix = "trunkline.security.output-moderation")
public class OutputModerationProperties {

    /** 总开关，默认关闭（灰度随版发布）。 */
    private boolean enabled = false;

    /** 命中动作：LOG 记录放行（灰度观测，默认）/ BLOCK 终止输出流。 */
    private DetectionAction action = DetectionAction.LOG;

    /** 流式会话滚动判定窗口（字符数，最小 64），防止缓冲无界增长。 */
    private int scanWindowChars = 512;

    /** 动作枚举。 */
    public enum DetectionAction {
        /** 命中只记审计放行（灰度观测）。 */
        LOG,
        /** 命中终止输出流（协议 error 帧），响应不发完。 */
        BLOCK
    }
}
