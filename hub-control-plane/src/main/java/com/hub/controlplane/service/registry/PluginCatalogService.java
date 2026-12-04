package com.hub.controlplane.service.registry;
import com.hub.clients.pipeline.PipelineClient;
import com.hub.clients.eval.EvaluationClient;
import com.hub.controlplane.config.GovernanceProperties;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.vo.registry.PluginCatalogEntryVO;
import com.hub.core.enums.*;
import com.hub.core.exception.HubException;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Profile;
/** 通过 clients 读取受保护的执行服务目录；任何依赖失败均明确报错。 */
@Service @Profile("middleware") @RequiredArgsConstructor
public class PluginCatalogService {
    /** 加工服务。 */ private final PipelineClient pipeline;
    /** 评测服务。 */ private final EvaluationClient evaluation;
    /** 内部身份配置。 */ private final GovernanceProperties properties;
    /** 离线元 Schema 校验。 */ private final PluginSchemaValidator schemas;
    /** 排序 Map 字段保证指纹不受键顺序影响。 */
    private final ObjectMapper json=new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    /**
     * 汇总两个服务的真实目录，不静默吞掉下游错误。
     * @return 包含来源及指纹的目录。
     */
    public List<PluginCatalogEntryVO> list() {
        try {
            if(properties.getInternalToken()==null || properties.getInternalToken().length()<32) throw new IllegalArgumentException();
            List<PluginCatalogEntryVO> result=new ArrayList<>();
            add(result,PluginExecutionService.PIPELINE,pipeline.plugins(properties.getInternalToken()));
            add(result,PluginExecutionService.EVAL_ENGINE,evaluation.plugins(properties.getInternalToken()));
            return List.copyOf(result);
        } catch(RuntimeException e) { throw new HubException(ErrorCode.SERVICE_UNAVAILABLE,"执行服务插件目录暂不可用"); }
    }
    /**
     * 验证服务归属、重复身份及离线 Schema 后加入目录。
     * @param target 目录。
     * @param service 真实来源。
     * @param descriptors 运行时声明。
     */
    private void add(List<PluginCatalogEntryVO> target,PluginExecutionService service,List<PluginDescriptor> descriptors) {
        Set<String> identities=new HashSet<>();
        for(var d:Objects.requireNonNull(descriptors)) {
            if((service==PluginExecutionService.PIPELINE)!=(d.getKind()==PluginKind.OPERATOR)
                    || !identities.add(d.getKind()+":"+d.getPluginId()+":"+d.getVersion())) throw new IllegalArgumentException();
            boolean capability=switch(d.getKind()) {
                case OPERATOR -> d.getCapability()==PluginCapability.ROW || d.getCapability()==PluginCapability.BATCH;
                case EVALUATOR -> d.getCapability()==PluginCapability.POINTWISE || d.getCapability()==PluginCapability.PAIRWISE;
                case ADAPTER -> d.getCapability()==PluginCapability.ADAPTER;
            };
            if(!capability) throw new IllegalArgumentException();
            schemas.requireSchema(d.getConfigSchema());
            target.add(new PluginCatalogEntryVO(service,d,fingerprint(d)));
        }
    }
    /**
     * 计算冻结元信息的内容指纹。
     * @param descriptor 元信息。
     * @return SHA-256 指纹。
     */
    public String fingerprint(PluginDescriptor descriptor) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(descriptor))); }
        catch(java.io.IOException | NoSuchAlgorithmException e) { throw new IllegalStateException("插件指纹不可用"); }
    }
}
