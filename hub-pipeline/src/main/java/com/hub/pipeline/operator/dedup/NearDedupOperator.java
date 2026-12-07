package com.hub.pipeline.operator.dedup;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.dto.pipeline.NearDedupConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.pipeline.operator.BuiltinOperator;
import com.hub.pipeline.operator.OperatorState;
import com.hub.pipeline.operator.OperatorValues;
import com.hub.pipeline.operator.StatefulOperator;
import java.io.Serial;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 以词项二元组、MinHash 与 LSH 选取候选，再按 Jaccard 复核。 */
@Component
public class NearDedupOperator extends BuiltinOperator implements StatefulOperator {

    /** 序列化版本。 */
    @Serial
    private static final long serialVersionUID = 1L;

    /** 汉字逐字切分，其他文字按连续词项切分。 */
    private static final Pattern TOKEN =
            Pattern.compile("\\p{IsHan}|[\\p{L}\\p{N}&&[^\\p{IsHan}]]+");

    /** {@inheritDoc} */
    @Override
    public String id() {
        return "hub.dedup.near";
    }

    /** {@inheritDoc} */
    @Override
    public PluginDescriptor descriptor() {
        return describe(
                "文本近重复去重",
                "MinHash/LSH 候选经 Jaccard 校验，保留首条代表样本",
                PluginCapability.BATCH,
                Map.of("textField", field(), "thresholdPercent", integer(50, 100)));
    }

    /** {@inheritDoc} */
    @Override
    public List<DataSample> apply(
            List<DataSample> samples,
            PipelineContext context,
            OperatorState state) {
        OperatorValues.requireSplit(samples, context);
        var config = OperatorValues.config(context, NearDedupConfig.class);
        double threshold = config.getThresholdPercent() / 100.0;
        var output = new ArrayList<DataSample>();
        for (var sample : samples) {
            var shingles = shingles(OperatorValues.text(sample, config.getTextField()));

            if (shingles.isEmpty()) {
                output.add(sample);
                continue;
            }

            var bands = bands(shingles, context.getSplit().name());
            boolean duplicate =
                    state.candidates(bands).stream()
                            .anyMatch(candidate -> similar(shingles, candidate, threshold));

            if (!duplicate) {
                var tokens = shingles.stream().sorted().map(HexFormat.of()::toHexDigits).toList();
                state.put(
                        OperatorValues.digest(context.getSplit() + ":" + sample.getSampleId()),
                        String.join(",", tokens),
                        bands);
                output.add(sample);
            }
        }

        return List.copyOf(output);
    }

    /**
     * 构造有界词项指纹，长文不静默截断。
     *
     * @param text 待比较文本。
     * @return 去重后的 64 位词项摘要。
     */
    private Set<Long> shingles(String text) {
        if (text.length() > 65536) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_NEAR_TEXT_LIMIT");
        }

        var normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        var matcher = TOKEN.matcher(normalized);
        var result = new LinkedHashSet<Long>();
        String previous = null;
        int count = 0;
        while (matcher.find()) {
            if (++count > 1024) {
                throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_NEAR_TEXT_LIMIT");
            }

            var token = matcher.group();

            if (previous != null) {
                result.add(hash(previous + " " + token));
            }
            previous = token;
        }
        if (previous != null && result.isEmpty()) {
            result.add(hash(previous));
        }

        return result;
    }

    /**
     * 将 64 个固定 MinHash 分成 32 个双值桶。
     *
     * @param shingles 词项摘要。
     * @param split 固定分区。
     * @return 带分区和桶位置的桶摘要。
     */
    private List<String> bands(Set<Long> shingles, String split) {
        var result = new ArrayList<String>();
        for (int band = 0; band < 32; band++) {
            long first = minimum(shingles, band * 2);
            long second = minimum(shingles, band * 2 + 1);
            result.add(OperatorValues.digest(split + ":" + band + ":" + first + ":" + second));
        }

        return result;
    }

    /**
     * 计算固定种子上的无符号最小哈希值。
     *
     * @param shingles 词项摘要。
     * @param seed 哈希种子序号。
     * @return 当前种子的最小哈希。
     */
    private long minimum(Set<Long> shingles, int seed) {
        long minimum = -1L;
        for (long value : shingles) {
            long mixed = value + (seed + 1L) * 0x9e3779b97f4a7c15L;
            mixed = (mixed ^ (mixed >>> 30)) * 0xbf58476d1ce4e5b9L;
            mixed = (mixed ^ (mixed >>> 27)) * 0x94d049bb133111ebL;
            mixed ^= mixed >>> 31;

            if (Long.compareUnsigned(mixed, minimum) < 0) {
                minimum = mixed;
            }
        }

        return minimum;
    }

    /**
     * 在确定性词项摘要上计算实际交并比。
     *
     * @param shingles 当前词项摘要集合。
     * @param candidate 已持久化候选。
     * @param threshold 相似度下限。
     * @return 是否达到配置阈值。
     */
    private boolean similar(
            Set<Long> shingles,
            String candidate,
            double threshold) {
        var values = candidate.split(",");
        int intersection = 0;
        for (var value : values) {
            if (shingles.contains(Long.parseUnsignedLong(value, 16))) {
                intersection++;
            }
        }

        return intersection >= threshold * (shingles.size() + values.length - intersection);
    }

    /**
     * 截取 SHA-256 高位作为词项摘要。
     *
     * @param value 单词或二元组。
     * @return 64 位摘要。
     */
    private long hash(String value) {
        return Long.parseUnsignedLong(OperatorValues.digest(value), 0, 16, 16);
    }
}
