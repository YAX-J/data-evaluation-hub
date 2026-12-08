package com.hub.controlplane.controller.dataset;

import com.hub.controlplane.service.auth.InternalScope;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.dataset.DatasetGovernanceService;
import com.hub.core.enums.Permission;
import com.hub.core.vo.dataset.DatasetVersionVO;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 正式套件绑定的受保护校验入口，要求服务身份和原始真实用户会话。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@Hidden
@RequestMapping("/internal/v1/projects/{projectId}/datasets/{datasetId}/versions/{versionId}")
public class InternalDatasetController {

    /** 服务身份边界与调用方范围。 */
    private final InternalServiceGuard guard;

    /** 项目、分区和已发布快照校验。 */
    private final DatasetGovernanceService governance;

    /**
     * 验证套件与门禁引用，拒绝任何 TRAIN 数据。
     *
     * @param caller 调用方服务标识。
     * @param token 受控服务密钥。
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 已发布版本。
     * @param permission 评测或门禁权限。
     * @return 允许绑定的冻结版本。
     */
    @GetMapping("/evaluation-reference")
    public DatasetVersionVO reference(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId,
            @RequestParam(defaultValue = "EVAL_WRITE") Permission permission) {
        guard.require(InternalScope.EVALUATION_REFERENCE, caller, token);
        return governance.evaluationReference(projectId, datasetId, versionId, permission);
    }
}
