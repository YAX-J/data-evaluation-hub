package com.hub.core.spi;

import com.hub.core.vo.dataset.DatasetSampleVO;

/** 可选向量或其他相似度扩展契约，运行与外部连接由控制面插件负责。 */
public interface LeakageSimilarityProvider {

    /**
     * 获取可审计的检测方法标识。
     *
     * @return 长度不超过一百的稳定标识。
     */
    String getId();

    /**
     * 对已授权本项目的候选与训练样本计算相似度。
     *
     * @param candidate 候选评测样本。
     * @param training 已发布训练样本。
     * @return 零到一之间的有限数值。
     */
    double similarity(DatasetSampleVO candidate, DatasetSampleVO training);
}
