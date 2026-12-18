package com.hub.eval.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.mapper.sut.InferenceCheckpointMapper;
import com.hub.eval.sut.SutFingerprint;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 真实序列化预测只重放内容，不重用工程观测。 */
class InferenceReplayTest {

    /** 源预测可读时推理计零，错版本与缺失预测均明确失败。 */
    @Test
    void stripsUsageAndFailsClosed() throws Exception {
        var mapper = mock(InferenceCheckpointMapper.class);
        var json = new ObjectMapper();
        var store = new InferenceResultStore(mapper, null, json, null);
        var sample = new DataSample("s", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of("prompt", "q"));
        var previous = new PredictionResult("s", "v", Map.of("text", "answer"), 54L, 4L, 5L, 3L, List.of());
        when(mapper.replay("project", "task", "s", SutFingerprint.sample(sample)))
                .thenReturn(json.writeValueAsString(previous));
        var replay = store.replay("project", "task", sample, "v");
        assertThat(replay.getCacheHit()).isTrue();
        assertThat(replay.getBilledTokens()).isZero();
        assertThat(replay.getPrediction().getOutput()).isEqualTo(previous.getOutput());
        assertThat(replay.getPrediction().getLatencyMs()).isNull();
        assertThat(replay.getPrediction().getInputTokens()).isZero();
        assertThat(store.replay("foreign", "task", sample, "v").getErrorCode()).isEqualTo("PREDICTION_SNAPSHOT_UNAVAILABLE");
        assertThat(store.replay("project", "task", sample, "new").getPrediction()).isNull();
    }
}
