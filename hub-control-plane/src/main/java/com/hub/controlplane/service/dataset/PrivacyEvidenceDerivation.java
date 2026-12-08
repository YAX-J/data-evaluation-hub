package com.hub.controlplane.service.dataset;

import com.hub.core.vo.dataset.DatasetSampleVO;
import java.util.List;

/**
 * 从已经通过分片证明核验的样本汇总算子审计计数。
 *
 * <p>调用方须先核对冻结图、当前租约和精确对象版本的字节证明。样本标签只用于统计替换记录。
 */
public final class PrivacyEvidenceDerivation {

    /** 脱敏算子逐行写入的检查标记。 */
    private static final String CHECKED_TAG = "piiChecked=true";

    /** 脱敏算子逐行写入的替换数量前缀。 */
    private static final String REDACTED_COUNT_PREFIX = "redactedCount=";

    /** 无状态派生工具不允许实例化。 */
    private PrivacyEvidenceDerivation() {}

    /**
     * 聚合一个真实分片全部行的脱敏标签。
     *
     * <p>代价：调用方已经为核对产物身份解码了整个分片，本方法只做有界的线性标签扫描，不产生额外对象或网络 IO。
     *
     * @param samples 控制面从固定对象版本解码出的分片样本。
     * @param operatorId 冻结的脱敏算子标识。
     * @param operatorVersion 冻结的脱敏算子版本。
     * @param taskId 产生该分片的真实任务标识。
     * @return 覆盖标记与累计替换数量；任一行为空、缺少标记或计数非法时 covered 为 false。
     */
    public static PrivacyEvidenceAggregate aggregate(
            List<DatasetSampleVO> samples,
            String operatorId,
            String operatorVersion,
            String taskId) {
        if (samples == null
                || samples.isEmpty()
                || operatorId == null
                || operatorVersion == null
                || taskId == null) {
            return new PrivacyEvidenceAggregate(false, 0L, operatorId, operatorVersion, taskId);
        }

        long redacted = 0;
        for (var sample : samples) {
            var tags = sample.getTags();

            if (tags == null || !tags.contains(CHECKED_TAG)) {
                return new PrivacyEvidenceAggregate(false, 0L, operatorId, operatorVersion, taskId);
            }

            var count = redactedCount(tags);

            if (count == null) {
                return new PrivacyEvidenceAggregate(false, 0L, operatorId, operatorVersion, taskId);
            }

            try {
                redacted = Math.addExact(redacted, count);
            } catch (ArithmeticException exception) {
                return new PrivacyEvidenceAggregate(false, 0L, operatorId, operatorVersion, taskId);
            }
        }

        return new PrivacyEvidenceAggregate(true, redacted, operatorId, operatorVersion, taskId);
    }

    /**
     * 读取恰好一条合法替换计数标签。
     *
     * @param tags 当前样本标签。
     * @return 非负计数；缺失、重复或非法时返回空。
     */
    private static Long redactedCount(List<String> tags) {
        Long count = null;
        for (var tag : tags) {
            if (!tag.startsWith(REDACTED_COUNT_PREFIX)) {
                continue;
            }
            if (count != null) {
                return null;
            }

            try {
                long parsed = Long.parseLong(tag.substring(REDACTED_COUNT_PREFIX.length()));

                if (parsed < 0) {
                    return null;
                }
                count = parsed;
            } catch (NumberFormatException exception) {
                return null;
            }
        }

        return count;
    }
}
