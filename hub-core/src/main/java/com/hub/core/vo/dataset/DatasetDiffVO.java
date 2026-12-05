package com.hub.core.vo.dataset;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 按完整样本目录计算的两个版本内容差异。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatasetDiffVO {

    /** 仅新版本包含的样本数。 */
    private long added;

    /** 仅旧版本包含的样本数。 */
    private long removed;

    /** 相同标识但内容或分区改变的样本数。 */
    private long changed;

    /** 内容及分区均相同的样本数。 */
    private long unchanged;
}
