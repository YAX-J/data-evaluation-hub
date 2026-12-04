package com.hub.controlplane.service.registry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.hub.clients.eval.EvaluationClient;
import com.hub.clients.pipeline.PipelineClient;
import com.hub.controlplane.config.GovernanceProperties;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginExecutionService;
import com.hub.core.enums.PluginKind;
import com.hub.core.exception.HubException;
import com.hub.core.vo.registry.PluginCatalogEntryVO;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 通过 clients 读取受保护的执行服务目录；任何依赖失败均明确报错。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class PluginCatalogService {

    /** 加工服务。 */
    private final PipelineClient pipeline;

    /** 评测服务。 */
    private final EvaluationClient evaluation;

    /** 内部身份配置。 */
    private final GovernanceProperties properties;

    /** 离线元 Schema 校验。 */
    private final PluginSchemaValidator schemas;

    /** 排序 Map 字段保证指纹不受键顺序影响。 */
    private final ObjectMapper json =
            new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    /**
     * 汇总两个服务的真实目录，不静默吞掉下游错误。
     *
     * @return 包含来源及指纹的目录。
     */
    public List<PluginCatalogEntryVO> list() {
        try {
            if (properties.getInternalToken() == null
                    || properties.getInternalToken().length() < 32) {
                throw new IllegalArgumentException();
            }

            List<PluginCatalogEntryVO> result = new ArrayList<>();
            add(
                    result,
                    PluginExecutionService.PIPELINE,
                    pipeline.plugins(properties.getInternalToken()));
            add(
                    result,
                    PluginExecutionService.EVAL_ENGINE,
                    evaluation.plugins(properties.getInternalToken()));

            return List.copyOf(result);
        } catch (RuntimeException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "执行服务插件目录暂不可用");
        }
    }

    /**
     * 验证服务归属、重复身份及离线 Schema 后加入目录。
     *
     * @param target 目录。
     * @param service 真实来源。
     * @param descriptors 运行时声明。
     */
    private void add(
            List<PluginCatalogEntryVO> target,
            PluginExecutionService service,
            List<PluginDescriptor> descriptors) {
        Set<String> identities = new HashSet<>();
        for (var descriptor : Objects.requireNonNull(descriptors)) {
            if ((service == PluginExecutionService.PIPELINE)
                            != (descriptor.getKind() == PluginKind.OPERATOR)
                    || !identities.add(
                            descriptor.getKind()
                                    + ":"
                                    + descriptor.getPluginId()
                                    + ":"
                                    + descriptor.getVersion())) {
                throw new IllegalArgumentException();
            }

            boolean capability =
                    switch (descriptor.getKind()) {
                        case OPERATOR ->
                                descriptor.getCapability() == PluginCapability.ROW
                                        || descriptor.getCapability() == PluginCapability.BATCH;
                        case EVALUATOR ->
                                descriptor.getCapability() == PluginCapability.POINTWISE
                                        || descriptor.getCapability() == PluginCapability.PAIRWISE;
                        case ADAPTER -> descriptor.getCapability() == PluginCapability.ADAPTER;
                    };

            if (!capability) {
                throw new IllegalArgumentException();
            }
            schemas.requireSchema(descriptor.getConfigSchema());
            target.add(new PluginCatalogEntryVO(service, descriptor, fingerprint(descriptor)));
        }
    }

    /**
     * 计算冻结元信息的内容指纹。
     *
     * @param descriptor 元信息。
     * @return SHA-256 指纹。
     */
    public String fingerprint(PluginDescriptor descriptor) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(json.writeValueAsBytes(descriptor)));
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("插件指纹不可用");
        }
    }
}
