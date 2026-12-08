package com.hub.controlplane.service.dataset;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.model.DatasetVersion;
import com.hub.core.model.LineageEdge;
import com.hub.core.vo.dataset.LineageEdgeVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** 版本元数据规则校验服务；不访问数据库或对象存储，也不代替资源归属与权限校验。 */
@Service
@Validated
public class DatasetVersionService {

    /**
     * 校验版本父引用和稳定存储地址；版本存在性、完整血缘图和权限由资源服务检查。
     *
     * @param version 待检查父引用和存储地址的版本元数据。
     * @throws com.hub.core.exception.HubException 输入或业务规则不满足要求时抛出。
     */
    public void validateVersion(@NotNull @Valid DatasetVersion version) {
        if (version == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "version is required");
        }

        // 保存稳定定位地址，拒绝凭证、临时签名参数和片段。
        var uri = version.getStorageUri();

        if (!uri.isAbsolute()
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new HubException(
                    ErrorCode.INVALID_ARGUMENT,
                    "storageUri must be absolute and contain no credentials, query or fragment");
        }

        // 此处只检查单个版本的父引用；完整图、版本存在与归属另由资源服务校验。
        var parents = version.getParentVersionIds();

        if (parents.contains(version.getVersionId())
                || new HashSet<>(parents).size() != parents.size()) {
            throw new HubException(
                    ErrorCode.INVALID_LINEAGE,
                    "Parent versions must be unique and exclude this version");
        }
    }

    /**
     * 校验单条血缘边不指向自身；不执行完整血缘图遍历。
     *
     * @param edge 待校验的版本血缘边。
     * @throws com.hub.core.exception.HubException 输入或业务规则不满足要求时抛出。
     */
    public void validateLineage(@NotNull @Valid LineageEdge edge) {
        if (edge == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "lineage edge is required");
        }
        if (edge.getParentVersionId().equals(edge.getChildVersionId())) {
            throw new HubException(
                    ErrorCode.INVALID_LINEAGE, "A lineage edge cannot reference itself");
        }
    }

    /**
     * 使用拓扑遍历验证完整血缘图无自环和有向环，避免递归栈深度限制。
     *
     * @param edges 当前授权范围内的完整边。
     */
    public void validateGraph(List<LineageEdgeVO> edges) {
        var degrees = new HashMap<String, Integer>();
        var children = new HashMap<String, List<String>>();
        for (var edge : edges) {
            if (edge.getSource().equals(edge.getTarget())) {
                throw new HubException(ErrorCode.INVALID_LINEAGE, "血缘不能指向自身");
            }
            degrees.putIfAbsent(edge.getSource(), 0);
            degrees.merge(edge.getTarget(), 1, Integer::sum);
            children.computeIfAbsent(edge.getSource(), key -> new ArrayList<>())
                    .add(edge.getTarget());
        }
        var queue = new ArrayDeque<String>();
        degrees.forEach(
                (node, degree) -> {
                    if (degree == 0) {
                        queue.add(node);
                    }
                });
        int visited = 0;
        while (!queue.isEmpty()) {
            String node = queue.remove();
            visited++;
            for (String child : children.getOrDefault(node, List.of())) {
                if (degrees.merge(child, -1, Integer::sum) == 0) {
                    queue.add(child);
                }
            }
        }
        if (visited != degrees.size()) {
            throw new HubException(ErrorCode.INVALID_LINEAGE, "血缘图存在有向环");
        }
    }
}
