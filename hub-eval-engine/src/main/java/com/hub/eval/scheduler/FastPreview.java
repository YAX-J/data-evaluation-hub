package com.hub.eval.scheduler;

import com.hub.core.vo.dataset.DatasetSampleVO;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;

/** 先统计各分层，再按最大余数分配精确样本数，第二遍按固定顺序均匀选取。 */
final class FastPreview {

    /** 快速预检采样百分比。 */
    private final int percent;

    /** 各层必要的计数和选择游标，不缓存原始样本。 */
    private final Map<String, Stratum> strata = new LinkedHashMap<>();

    /** 预检需实际选择的样本总数。 */
    private long total;

    /**
     * 创建一次可复现的分层采样。
     *
     * @param percent 采样比例，取五至十。
     */
    FastPreview(int percent) {
        this.percent = percent;
    }

    /**
     * 第一遍统计分区、模态及首标签。
     *
     * @param sample 当前样本。
     */
    void count(DatasetSampleVO sample) {
        strata.computeIfAbsent(key(sample), Stratum::new).count++;
        total++;
    }

    /**
     * 按比例分配确定性名额，下界取一以支持极小样本集。
     *
     * @return 本次快速预检样本数。
     */
    long allocate() {
        long requested = (total * percent + 99) / 100;
        long allocated = 0;
        for (var stratum : strata.values()) {
            stratum.quota = stratum.count * percent / 100;
            allocated += stratum.quota;
        }
        strata.values().stream()
                .sorted(Comparator.<Stratum>comparingLong(group -> group.count * percent % 100)
                        .reversed().thenComparing(group -> group.key))
                .limit(requested - allocated)
                .forEach(group -> group.quota++);
        return requested;
    }

    /**
     * 第二遍按每层顺序均匀选取分配的稳定位置。
     *
     * @param sample 当前样本。
     * @return 本条是否进入快速预检。
     */
    boolean select(DatasetSampleVO sample) {
        var stratum = strata.get(key(sample));
        long previous = stratum.seen++ * stratum.quota / stratum.count;
        return stratum.seen * stratum.quota / stratum.count > previous;
    }

    /**
     * 按数据分区、模态和首标签归组。
     *
     * @param sample 当前样本。
     * @return 稳定分层键。
     */
    private String key(DatasetSampleVO sample) {
        var tags = sample.getTags();
        String tag = tags == null || tags.isEmpty() ? "" : tags.getFirst();
        return sample.getSplit().name() + ":" + sample.getModality().name() + ":" + tag;
    }

    /** 用于两遍选择的轻量分层状态。 */
    @RequiredArgsConstructor
    private static final class Stratum {

        /** 取整并列时使用的稳定排序键。 */
        private final String key;

        /** 层内样本数。 */
        private long count;

        /** 层内应选数。 */
        private long quota;

        /** 已访问位置。 */
        private long seen;
    }
}
