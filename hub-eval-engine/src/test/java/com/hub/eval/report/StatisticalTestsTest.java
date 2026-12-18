package com.hub.eval.report;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证配对统计和置信区间的可复现性。 */
class StatisticalTestsTest {

    /** 空样本不出结论，差异显著与完全一致的数据可正确区分。 */
    @Test
    void testsPairedDifferences() {
        var json = new ObjectMapper();
        var row = json.createObjectNode();
        assertThat(StatisticalTests.paired(row, "k").getPValue()).isNull();
        row.set("differences", json.valueToTree(Collections.nCopies(10, -1)));
        assertThat(StatisticalTests.paired(row, "k").getPValue()).isEqualTo(2.0 / 1024);
        row.put("continuous", 10);
        row.set("differences", json.valueToTree(Collections.nCopies(10, 0.4)));
        assertThat(StatisticalTests.paired(row, "k").getPValue()).isLessThan(0.05);
        row.set("differences", json.valueToTree(Collections.nCopies(10, 0)));
        assertThat(StatisticalTests.paired(row, "k").getPValue()).isOne();
        row.put("continuous", 0);
        assertThat(StatisticalTests.paired(row, "k").getPValue()).isOne();
    }

    /** 小样本按固定种子重采样，单值不足，大样本使用标准误差。 */
    @Test
    void repeatableIntervals() {
        var json = new ObjectMapper();
        var row = json.valueToTree(Map.of("size", 4, "value", 0.5, "observations", List.of(0.2, 0.4, 0.6, 0.8)));
        var interval = StatisticalTests.interval(row, "suite");
        assertThat(interval).isEqualTo(StatisticalTests.interval(row, "suite"));
        assertThat(interval[0]).isBetween(0.2, 0.49);
        assertThat(interval[1]).isBetween(0.51, 0.8);
        assertThat(StatisticalTests.interval(json.createObjectNode().put("size", 1), "s")[0]).isNull();
        var large = json.valueToTree(Map.of("size", 5001, "value", 0.5, "deviation", 0.5));
        assertThat(StatisticalTests.interval(large, "s")[0]).isBetween(0.48, 0.5);
    }

    /** 超过五千条配对样本使用充分统计量，无需在内存展开大数组。 */
    @Test
    void handlesLargePairedSummaryWithoutArrays() {
        var json = new ObjectMapper();
        var binary = json.createObjectNode();
        binary.putArray("differences");
        binary.put("paired_count", 10000).put("continuous", 0).put("improved", 120).put("regressed", 40);
        var mcnemar = StatisticalTests.paired(binary, "k");
        assertThat(mcnemar.getTestMethod()).isEqualTo("MCNEMAR");
        assertThat(mcnemar.getPValue()).isLessThan(0.001);

        var hugeBinary = json.createObjectNode();
        hugeBinary.putArray("differences");
        hugeBinary.put("paired_count", 200000).put("continuous", 0).put("improved", 60000).put("regressed", 59000);
        var approx = StatisticalTests.paired(hugeBinary, "k");
        assertThat(approx.getTestMethod()).isEqualTo("MCNEMAR");
        assertThat(approx.getPValue()).isLessThan(0.01);

        var continuous = json.createObjectNode();
        continuous.putArray("differences");
        continuous.put("paired_count", 10000).put("continuous", 10000).put("diff_mean", 0.02).put("diff_deviation", 0.1);
        var normal = StatisticalTests.paired(continuous, "k");
        assertThat(normal.getTestMethod()).isEqualTo("PAIRED_NORMAL");
        assertThat(normal.getPValue()).isLessThan(0.001);

        continuous.put("diff_mean", 0.0).put("diff_deviation", 0.0);
        assertThat(StatisticalTests.paired(continuous, "k").getPValue()).isOne();
        continuous.put("diff_mean", 0.05).put("diff_deviation", 0.0);
        assertThat(StatisticalTests.paired(continuous, "k").getPValue()).isZero();
    }
}
