package com.hub.eval.service.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 封箱偏好统计。 */
class BradleyTerryTest {

    /** 全胜时得到有限结果，无投票不生成虚假排名。 */
    @Test
    void ranksClosedPreferences() {
        Map<String, Object> row = Map.of("first_target", "a", "second_target", "b", "preference", "SECOND");
        var votes = Collections.nCopies(8, row);
        var ranking = BradleyTerry.rank(votes, "eval");
        assertThat(ranking.getFirst().getSutId()).isEqualTo("b");
        assertThat(ranking.getFirst().getCiLow()).isFinite();
        assertThat(ranking).isEqualTo(BradleyTerry.rank(votes, "eval"));
        assertThat(BradleyTerry.rank(List.of(), "eval")).isEmpty();
    }
}
