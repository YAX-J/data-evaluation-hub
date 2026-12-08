package com.hub.eval.evaluator.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 校验隔离参数、失败关闭和统计计分。 */
class SandboxEvaluatorsTest {

    /** 容器必须关闭网络和写权限，并附带资源上界。 */
    @Test
    void optionsKeepUntrustedProgramsInsideRestrictedContainer() {
        var sandbox = new DockerSandbox(new SandboxProperties(), new ObjectMapper());
        assertThat(sandbox.command("fixture", "python@sha256:" + "a".repeat(64), "harness"))
                .contains("--network=none", "--read-only", "--cap-drop=ALL", "--pids-limit=24",
                        "--memory=256m", "--cpus=0.5", "--pull=never", "--user=65534:65534")
                .doesNotContain("--privileged", "--volume", "-v");
        assertThatThrownBy(() -> sandbox.run("harness", Map.of())).isInstanceOf(HubException.class);
    }

    /** 样本具有一个通过候选，使用无偏公式计算 pass@k。 */
    @Test
    void computesPassAtKAndComparesSqlMultisets() throws Exception {
        assertThat(SandboxEvaluators.passProbability(5, 1, 2)).isCloseTo(0.4, within(1e-10));
        assertThat(SandboxEvaluators.passProbability(4, 3, 2)).isEqualTo(1);
        var mapper = new ObjectMapper();
        var runtime = mock(DockerSandbox.class);
        when(runtime.run(anyString(), anyMap())).thenReturn(
                mapper.readTree("{\"expected\":[[1],[1],[2]],\"actual\":[[2],[1],[1]]}"));
        var sample = new DataSample("sample", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(),
                Map.of("sqliteSetup", "CREATE TABLE fixture(id INTEGER)", "referenceSql", "SELECT id FROM fixture"));
        var response = new PredictionResult("sample", "target", Map.of("text", "SELECT id FROM fixture"),
                null, null, null, null, List.of());
        var rule = new SandboxEvaluators(runtime, mapper).sqlExecution();
        assertThat(rule.evaluate(sample, response, new EvaluationContext("p", "t", "s", Map.of())).getScore()).isEqualTo(1);
        assertThat(rule.evaluate(sample, response,
                new EvaluationContext("p", "t", "s", Map.of("ordered", true))).getScore()).isZero();
    }
}
