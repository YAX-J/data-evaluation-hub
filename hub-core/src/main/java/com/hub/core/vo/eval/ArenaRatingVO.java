package com.hub.core.vo.eval;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 封箱盲测相对实力及重采样区间。 */
@Data
@AllArgsConstructor
public class ArenaRatingVO {

    /** 目标。 */
    private String sutId;

    /** 归一化实力。 */
    private double rating;

    /** 区间下界。 */
    private Double ciLow;

    /** 区间上界。 */
    private Double ciHigh;

    /** 有效票数。 */
    private int votes;
}
