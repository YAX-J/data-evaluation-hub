package com.hub.eval.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.hub.core.vo.report.SignificanceVO;
import java.util.Arrays;
import java.util.SplittableRandom;

/** 固定排序和种子的样本级重采样，统计量不受分页或分片合并顺序影响。 */
public final class StatisticalTests {

    /** 固定重采样次数。 */
    private static final int ROUNDS = 1000;

    /** 禁止实例化。 */
    private StatisticalTests() {}

    /**
     * 计算归一化指标均值的百分位区间，大样本沿用正态近似。
     *
     * @param row 包含均值、有效数、标准差及小样本观测的聚合行。
     * @param seed 数据集与指标种子。
     * @return 两端点，证据不足时均为空。
     */
    public static Double[] interval(JsonNode row, String seed) {
        long count = row.path("size").asLong();
        double mean = row.path("value").asDouble();
        if (count > 5000) {
            double deviation = row.path("deviation").asDouble(Double.NaN);
            if (Double.isFinite(deviation)) {
                double margin = 1.96 * deviation / Math.sqrt(count);
                return new Double[] {Math.max(0, mean - margin), Math.min(1, mean + margin)};
            }
        }
        if (count < 2 || count > 5000 || row.path("observations").size() != count) {
            return new Double[2];
        }
        var data = values(row.path("observations"));
        var means = bootstrap(data, seed);
        return new Double[] {Math.max(data[0], means[24]), Math.min(data[data.length - 1], means[974])};
    }

    /**
     * 仅对同题同指纹的有效配对执行双侧检验，大样本使用充分统计量避免大数组回传与重采样阻塞。
     *
     * @param row 差值或大样本充分统计量及非二元配对数。
     * @param seed 任务和指标种子。
     * @return 检验名与双侧概率。
     */
    public static SignificanceVO paired(JsonNode row, String seed) {
        var data = values(row.path("differences"));
        if (data.length >= 2) {
            if (row.path("continuous").asLong() == 0) {
                int up = 0;
                int down = 0;
                for (double value : data) {
                    if (value > 0) {
                        up++;
                    } else if (value < 0) {
                        down++;
                    }
                }
                return new SignificanceVO("MCNEMAR", mcnemar(up, down));
            }
            double effect = Arrays.stream(data).average().orElseThrow();
            int extreme = 0;
            for (double mean : bootstrap(data, seed)) {
                if (Math.abs(mean - effect) >= Math.abs(effect)) {
                    extreme++;
                }
            }
            return new SignificanceVO("PAIRED_BOOTSTRAP", (extreme + 1.0) / (ROUNDS + 1));
        }

        long count = row.path("paired_count").asLong(0);
        if (count < 2) {
            return new SignificanceVO("INSUFFICIENT_SAMPLES", null);
        }
        if (row.path("continuous").asLong(0) == 0) {
            long up = row.path("improved").asLong(-1);
            long down = row.path("regressed").asLong(-1);
            if (up < 0 || down < 0) {
                return new SignificanceVO("INSUFFICIENT_SAMPLES", null);
            }
            return new SignificanceVO("MCNEMAR", mcnemar(up, down));
        }
        double mean = row.path("diff_mean").asDouble(Double.NaN);
        double deviation = row.path("diff_deviation").asDouble(Double.NaN);
        if (!Double.isFinite(mean) || !Double.isFinite(deviation) || deviation < 0) {
            return new SignificanceVO("INSUFFICIENT_SAMPLES", null);
        }
        if (deviation == 0) {
            return new SignificanceVO("PAIRED_NORMAL", mean == 0 ? 1.0 : 0.0);
        }
        double z = Math.abs(mean) / (deviation / Math.sqrt(count));
        return new SignificanceVO("PAIRED_NORMAL", Math.clamp(erfc(z / Math.sqrt(2.0)), 0.0, 1.0));
    }

    /**
     * 计算二元配对 McNemar 双侧概率；样本极多时平滑切换到连续性校正正态近似。
     *
     * @param up 正向改善配对数。
     * @param down 负向退化配对数。
     * @return 双侧概率。
     */
    private static double mcnemar(long up, long down) {
        long n = up + down;
        if (n == 0) {
            return 1.0;
        }
        if (n > 100_000) {
            double z = Math.max(0.0, Math.abs(up - down) - 1.0) / Math.sqrt(n);
            return Math.clamp(erfc(z / Math.sqrt(2.0)), 0.0, 1.0);
        }
        // 从较小尾端累加二项分布，使用对数避免 2^-n 下溢。
        double log = -n * Math.log(2);
        double tail = Math.exp(log);
        long minor = Math.min(up, down);
        for (long i = 1; i <= minor; i++) {
            log += Math.log((n - i + 1.0) / i);
            tail += Math.exp(log);
        }
        return Math.min(1.0, 2 * tail);
    }

    /**
     * 计算互补误差函数 erfc(x)（Abramowitz & Stegun 7.1.26，最大误差小于 1.5e-7）。
     *
     * @param x 非负自变量。
     * @return 近似互补误差函数值。
     */
    private static double erfc(double x) {
        double abs = Math.abs(x);
        double t = 1.0 / (1.0 + 0.3275911 * abs);
        double poly = (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t
                - 0.284496736) * t + 0.254829592) * t;
        double value = poly * Math.exp(-abs * abs);
        return x >= 0 ? value : 2.0 - value;
    }

    /**
     * 固定顺序以保证跨节点重放一致。
     *
     * @param array 分值。
     * @return 排序后的分值。
     */
    private static double[] values(JsonNode array) {
        double[] result = new double[array.size()];
        int index = 0;
        for (var element : array) {
            result[index++] = element.asDouble();
        }
        Arrays.sort(result);
        return result;
    }

    /**
     * 有放回地抽取整组配对或单指标样本。
     *
     * @param data 排序样本。
     * @param seed 稳定种子。
     * @return 排序后的均值。
     */
    private static double[] bootstrap(double[] data, String seed) {
        var random = new SplittableRandom(seed.hashCode());
        double[] means = new double[ROUNDS];
        for (int round = 0; round < ROUNDS; round++) {
            double sum = 0;
            for (int i = 0; i < data.length; i++) {
                sum += data[random.nextInt(data.length)];
            }
            means[round] = Math.clamp(sum / data.length, data[0], data[data.length - 1]);
        }
        Arrays.sort(means);
        return means;
    }
}
