package com.hub.core.spi.pipeline;

import com.hub.core.spi.registry.PluginDescriptorProvider;

/**
 * 可部署的向量语义去重插件契约。
 *
 * <p>插件通过自己的描述声明嵌入模型和向量索引配置引用。外部访问必须从部署端建立， 向量索引及查询同时按项目、运行、节点和分区隔离。独立于事务的外部索引需要支持重放，
 * 并以固定输入和检查点为准，未提交的样本不能作为后续有效候选。
 */
public interface SemanticDeduplicationOperator extends BatchOperator, PluginDescriptorProvider {}
