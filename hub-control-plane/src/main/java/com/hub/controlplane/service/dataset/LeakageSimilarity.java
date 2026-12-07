package com.hub.controlplane.service.dataset;

import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import java.text.Normalizer;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 跨分区内容指纹和 Unicode 字符 n-gram 比较，不把业务算法放入 core。 */
@Service
@RequiredArgsConstructor
public class LeakageSimilarity {

    /** 与真实导入保持一致的有界规范化编码。 */
    private final DatasetSampleConverter converter;

    /**
     * 计算不依赖分区、标签、样本标识的内容指纹。
     *
     * @param sample 实际样本。
     * @return SHA-256 内容指纹。
     */
    public String contentHash(DatasetSampleVO sample) {
        return TaskRules.digest(
                converter.encode(
                        Map.of(
                                "modality",
                                sample.getModality().name(),
                                "payload",
                                payload(sample))));
    }

    /**
     * 提取确定性文本并生成片段集合，空白载荷不参与近重复匹配。
     *
     * @param sample 实际样本。
     * @param size 字符片段长度。
     * @param limit 字符数上界。
     * @return 有界片段集合。
     */
    public Set<String> grams(
            DatasetSampleVO sample,
            int size,
            int limit) {
        if (size < 1 || size > 10 || limit < 1) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "防泄漏片段策略不合法");
        }

        var text = new StringBuilder();
        append(payload(sample), text);
        var normalized =
                Normalizer.normalize(text.toString(), Normalizer.Form.NFKC)
                        .toLowerCase(Locale.ROOT)
                        .replaceAll("\\s+", " ")
                        .strip();
        var points = normalized.codePoints().toArray();

        if (points.length > limit) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "LEAKAGE_TEXT_LIMIT");
        }

        var result = new HashSet<String>();

        if (points.length == 0) {
            return result;
        }

        int width = Math.min(size, points.length);
        for (int index = 0; index <= points.length - width; index++) {
            result.add(new String(points, index, width));
        }

        return result;
    }

    /**
     * 计算集合 Jaccard，相同空集合不构成泄漏证据。
     *
     * @param left 候选片段。
     * @param right 训练片段。
     * @return 零到一的相似度。
     */
    public double jaccard(Set<String> left, Set<String> right) {
        if (left.isEmpty() || right.isEmpty()) {
            return 0.0;
        }

        long intersection = left.stream().filter(right::contains).count();

        return (double) intersection / (left.size() + right.size() - intersection);
    }

    /**
     * 移除导入信封字段，原分区与标识不能影响内容比较。
     *
     * @param sample 已规范化样本。
     * @return 排序的载荷视图。
     */
    private Map<String, Object> payload(DatasetSampleVO sample) {
        var result = new TreeMap<>(sample.getPayload());
        Set.of("id", "sampleId", "split", "tags").forEach(result::remove);

        return result;
    }

    /**
     * 按稳定字段顺序提取文本值，字段名与空值不作为语义匹配证据。
     *
     * @param value 当前有界节点。
     * @param text 文本缓冲。
     */
    private void append(Object value, StringBuilder text) {
        if (value instanceof Map<?, ?> map) {
            map.entrySet().stream()
                    .sorted(
                            (left, right) ->
                                    left.getKey().toString().compareTo(right.getKey().toString()))
                    .forEach(entry -> append(entry.getValue(), text));
        } else if (value instanceof Collection<?> items) {
            items.forEach(item -> append(item, text));
        } else if (value != null) {
            text.append(value).append(' ');
        }
    }
}
