package com.hub.controlplane.dataset;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.model.DatasetVersion;
import com.hub.core.model.LineageEdge;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.HashSet;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** Pure metadata rule checks; no database, storage access or resource authorization is performed here. */
@Service
@Validated
public class DatasetVersionService {
    public void validateVersion(@NotNull @Valid DatasetVersion version) {
        if (version == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "version is required");
        }
        var uri = version.getStorageUri();
        if (!uri.isAbsolute() || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT,
                    "storageUri must be absolute and contain no credentials, query or fragment");
        }
        var parents = version.getParentVersionIds();
        if (parents.contains(version.getVersionId()) || new HashSet<>(parents).size() != parents.size()) {
            throw new HubException(ErrorCode.INVALID_LINEAGE, "Parent versions must be unique and exclude this version");
        }
    }

    public void validateLineage(@NotNull @Valid LineageEdge edge) {
        if (edge == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "lineage edge is required");
        }
        if (edge.getParentVersionId().equals(edge.getChildVersionId())) {
            throw new HubException(ErrorCode.INVALID_LINEAGE, "A lineage edge cannot reference itself");
        }
    }
}
