package com.hub.controlplane.service.registry;

import com.hub.core.dto.registry.PluginRegisterRequest;
import com.hub.core.dto.registry.PluginValidateRequest;
import com.hub.core.dto.registry.ResourceStatusRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.registry.PluginCatalogEntryVO;
import com.hub.core.vo.registry.PluginVO;
import com.hub.core.vo.registry.SchemaValidationVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 项目插件管理接口，不执行插件。 */
public interface PluginService {

    /**
     * 执行服务验证任务插件引用，按插件类型检查项目任务权限。
     *
     * @param projectId 项目。
     * @param id 登记引用。
     * @return 可用快照，不执行插件。
     */
    PluginVO reference(@NotBlank String projectId, @NotBlank String id);

    /**
     * 读取真实目录。
     *
     * @param projectId 项目。
     * @return 服务目录。
     */
    List<PluginCatalogEntryVO> catalog(@NotBlank String projectId);

    /**
     * 读取项目登记页。
     *
     * @param projectId 项目。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param query 名称。
     * @return 登记页。
     */
    PageVO<PluginVO> list(
            @NotBlank String projectId,
            @Min(1) int page,
            @Min(1) @Max(100) int pageSize,
            @NotNull @Size(max = 200) String query);

    /**
     * 登记真实版本。
     *
     * @param projectId 项目。
     * @param request 选中的目录项。
     * @return 冻结快照。
     */
    PluginVO register(@NotBlank String projectId, @NotNull @Valid PluginRegisterRequest request);

    /**
     * 修改启停状态。
     *
     * @param projectId 项目。
     * @param id 登记引用。
     * @param request 状态及修订。
     * @return 最新状态。
     */
    PluginVO changeStatus(
            @NotBlank String projectId,
            @NotBlank String id,
            @NotNull @Valid ResourceStatusRequest request);

    /**
     * 验证配置及运行时一致性。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @param request 配置。
     * @return 安全校验结果。
     */
    SchemaValidationVO validate(
            @NotBlank String projectId,
            @NotBlank String id,
            @NotNull @Valid PluginValidateRequest request);
}
