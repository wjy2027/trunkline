package org.unreal.modelrouter.auth.security.output;

import org.unreal.modelrouter.auth.security.injection.InjectionRule;
import org.unreal.modelrouter.enterprise.spi.ModerationProvider;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * OSS 内置输出扫描判定 provider（W3，v0.5.0 守得更牢）。
 *
 * <p>装配位置：{@code TrunklineEnterpriseAutoConfiguration} 的
 * {@code @ConditionalOnMissingBean(ModerationProvider.class)} 兜底 Bean 按配置
 * 参数化——enabled=false 时保持 {@code NoopModerationProvider} 零开销语义；
 * enabled=true 时返回本实现。企业 jar 注册真实 provider Bean 时本实现自动退位
 * （open-core 语义，同 {@code OutboundContentInspector} 先例）。</p>
 *
 * <p>会话判定：滚动窗口（{@code scanWindowChars}）内复用 G10 注入规则面。
 * BLOCK 动作首个新命中即终止流；LOG 动作只记审计放行（灰度观测）。
 * 同一会话内已记录过的规则 id 去重，避免同一命中段跨帧重复审计。</p>
 *
 * <p>输入侧 {@link #check} 恒放行——输入防注入是 G10 过滤器的职责，本类只管输出。</p>
 *
 * @author Trunkline Team
 */
public class LocalRuleOutputModerationProvider implements ModerationProvider {

    private final OutputScanService scanService;

    public LocalRuleOutputModerationProvider(final OutputScanService scanService) {
        this.scanService = scanService;
    }

    @Override
    public ModerationDecision check(final ModerationInput input) {
        // 输入侧恒放行：G10 注入检测过滤器已覆盖输入，本 provider 只管输出。
        return ModerationDecision.allow();
    }

    @Override
    public Optional<OutputSession> openOutputSession(final ModerationInput input) {
        if (!scanService.isEnabled()) {
            return Optional.empty();
        }
        return Optional.of(new LocalRuleOutputSession(scanService, input));
    }

    /** 单次订阅绑定的会话（Reactor 保证 onNext 串行，不要求线程安全）。 */
    static final class LocalRuleOutputSession implements OutputSession {

        private final OutputScanService scanService;
        private final ModerationInput input;
        private final int windowChars;
        private final StringBuilder buffer = new StringBuilder();
        private final Set<String> recordedRuleIds = new HashSet<>();

        LocalRuleOutputSession(final OutputScanService scanService, final ModerationInput input) {
            this.scanService = scanService;
            this.input = input;
            this.windowChars = scanService.getWindowChars();
        }

        @Override
        public OutputDecision checkChunk(final OutputChunk chunk) {
            if (chunk == null) {
                return OutputDecision.allow();
            }
            if (chunk.terminal() || chunk.delta() == null) {
                // 终止帧 / 无文本帧：无新文本可审，尾部残留由 finish() 冲刷
                return OutputDecision.allow();
            }
            try {
                buffer.append(chunk.delta());
                if (buffer.length() > windowChars) {
                    buffer.delete(0, buffer.length() - windowChars);
                }
                final List<InjectionRule> hits = scanService.match(buffer.toString());
                final List<InjectionRule> newHits = hits.stream()
                        .filter(rule -> rule != null && recordedRuleIds.add(rule.getId()))
                        .toList();
                if (newHits.isEmpty()) {
                    return OutputDecision.allow();
                }
                final OutputModerationProperties.DetectionAction action = scanService.getAction();
                scanService.recordAudit(newHits, input.model(), input.username(), action.name());
                if (action == OutputModerationProperties.DetectionAction.BLOCK) {
                    // reason 不得包含待审原文或敏感词，只给固定语汇
                    return OutputDecision.block("output blocked by security policy");
                }
                return OutputDecision.allow();
            } catch (Exception e) {
                // fail-open：判定异常放行，不让安全组件成为可用性单点
                return OutputDecision.allow();
            }
        }

        @Override
        public OutputDecision finish() {
            // 命中已在 checkChunk 即时判定（BLOCK 已终止流）；此处冲刷暂存帧
            return OutputDecision.allow();
        }
    }
}
